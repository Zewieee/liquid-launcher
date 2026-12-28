package local.launcherfix;

import org.xml.sax.*;
import org.xml.sax.helpers.DefaultHandler;
import javax.xml.parsers.SAXParserFactory;
import java.io.StringReader;
import java.util.*;
import java.util.regex.*;

/** Bounded TTML/QRC readers. XML never resolves a DTD or an external entity. */
final class ProviderLyrics {
    private static final Pattern QLINE = Pattern.compile("\\[(\\d+),(\\d+)\\]");
    private static final Pattern QWORD = Pattern.compile("\\((\\d+),(\\d+)\\)");
    private static final Pattern HEADER = Pattern.compile("\\[(ti|ar|offset):([^\\]]*)\\]", Pattern.CASE_INSENSITIVE);
    private static final Pattern CREDIT = Pattern.compile("^(?:作[词詞曲]|[编編]曲|制作人|製作人|Lyrics(?: by)?|Composed(?: by)?|Arranged(?: by)?|Producer)\\s*[:：].*", Pattern.CASE_INSENSITIVE);
    private static final Pattern XML_DECL = Pattern.compile("<!\\s*(DOCTYPE|ENTITY)", Pattern.CASE_INSENSITIVE);

    static long time(String value) {
        if (value == null) throw new IllegalArgumentException("Missing time");
        value = value.trim();
        if (value.isEmpty()) throw new IllegalArgumentException("Missing time");
        double scale = 1000;
        if (value.endsWith("ms")) { scale = 1; value = value.substring(0, value.length() - 2).trim(); }
        else if (value.endsWith("s")) value = value.substring(0, value.length() - 1).trim();
        if (!value.matches("\\d+(?:\\.\\d+)?|\\d+:[0-5]\\d(?:\\.\\d+)?|\\d+:[0-5]\\d:[0-5]\\d(?:\\.\\d+)?"))
            throw new IllegalArgumentException("Unsupported time");
        double seconds = 0;
        for (String part : value.split(":")) seconds = seconds * 60 + Double.parseDouble(part);
        double result = seconds * scale;
        if (Double.isNaN(result) || Double.isInfinite(result) || result > 86400000) throw new IllegalArgumentException("Time bounds");
        return Math.round(result);
    }

    private static long integer(String value) {
        try {
            long result = Long.parseLong(value);
            if (result < 0 || result > 86400000) throw new IllegalArgumentException("Time bounds");
            return result;
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("Time bounds", invalid);
        }
    }

    private static void xml(String text, DefaultHandler handler) {
        if (text == null || text.length() > 262144 || XML_DECL.matcher(text).find())
            throw new IllegalArgumentException("Unsupported XML declaration/size");
        try {
            SAXParserFactory factory = SAXParserFactory.newInstance();
            factory.setNamespaceAware(true);
            XMLReader reader = factory.newSAXParser().getXMLReader();
            reader.setEntityResolver((publicId, systemId) -> { throw new SAXException("External entity rejected"); });
            reader.setContentHandler(handler);
            reader.setErrorHandler(handler);
            reader.parse(new InputSource(new StringReader(text)));
        } catch (Exception invalid) {
            throw new IllegalArgumentException("Invalid lyric XML", invalid);
        }
    }

    private static String tag(String local, String qualified) {
        return local == null || local.isEmpty() ? qualified.replaceFirst("^.*:", "") : local;
    }

    private static String attrByLocal(Attributes a, String targetLocal) {
        if (a == null) return null;
        for (int i = 0; i < a.getLength(); i++) {
            if (targetLocal.equals(tag(a.getLocalName(i), a.getQName(i)))) {
                return a.getValue(i);
            }
        }
        return null;
    }

    private static boolean sameBaseLang(String a, String b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) return false;
        String ba = a.split("[-_]")[0].toLowerCase(Locale.ROOT);
        String bb = b.split("[-_]")[0].toLowerCase(Locale.ROOT);
        return !ba.isEmpty() && ba.equals(bb);
    }

    private static int scoreTranslationLang(String lang, String rootLang) {
        if (lang == null || lang.trim().isEmpty()) return 5;
        String low = lang.trim().toLowerCase(Locale.ROOT);
        if (low.contains("-latn")) return -1;
        if (sameBaseLang(low, rootLang)) return -1;
        if (low.startsWith("en")) return 25;
        if (low.startsWith("vi")) return 24;
        return 10;
    }

    private static int scoreTranslitLang(String lang) {
        if (lang == null || lang.trim().isEmpty()) return 10;
        return lang.toLowerCase(Locale.ROOT).contains("latn") ? 20 : 10;
    }

    private static boolean isCjkOrKana(char c) {
        Character.UnicodeScript script = Character.UnicodeScript.of(c);
        return script == Character.UnicodeScript.HAN || script == Character.UnicodeScript.HIRAGANA
            || script == Character.UnicodeScript.KATAKANA || (c >= 0x3000 && c <= 0x303F) || (c >= 0xFF01 && c <= 0xFF60);
    }

    private static final class Row {
        final long start, end;
        final String key;
        final StringBuilder text = new StringBuilder();
        final StringBuilder inlineRomaji = new StringBuilder();
        final StringBuilder inlineTranslation = new StringBuilder();
        final ArrayList<Lyrics.Word> words = new ArrayList<>();
        Row(long start, long end, String key) {
            if (end < start) throw new IllegalArgumentException("Inverted lyric range");
            this.start = start;
            this.end = end;
            this.key = key == null ? "" : key.trim();
        }
    }

    private static final class HeadEntry {
        final String text;
        final Lyrics.Word[] words;
        HeadEntry(String text, Lyrics.Word[] words) {
            this.text = text;
            this.words = words;
        }
    }

    private static final class Span {
        final int depth, from;
        final long start, end;
        boolean child;
        Span(int depth, int from, long start, long end) {
            this.depth = depth;
            this.from = from;
            this.start = start;
            this.end = end;
        }
    }

    static Lyrics ttml(String value, long duration) {
        return ttml(value, duration, false, -1L);
    }

    static Lyrics ttml(String value, long duration, boolean exactRecording) {
        return ttml(value, duration, exactRecording, -1L);
    }

    static Lyrics ttml(String value, long duration, boolean exactRecording, long customToleranceMs) {
        final long bodyTolerance = customToleranceMs >= 0L ? customToleranceMs
            : (exactRecording && duration >= 120_000L
                ? Math.min(10_000L, Math.round(duration * 0.06)) : 2000L);
        final long maxAllowedEnd = duration + bodyTolerance;
        final TreeMap<Long, Row> rows = new TreeMap<>();
        final HashMap<String, HeadEntry> headRomaji = new HashMap<>();
        final HashMap<String, String> headTranslations = new HashMap<>();

        xml(value, new DefaultHandler() {
            int depth, bodyDepth, skipDepth, total, wordCount;
            int inlineRoleDepth, inlineRoleKind; // 1 = transliteration, 2 = translation
            boolean inlinePendingSpace;
            String rootLang = "";

            // <head> <translations> & <transliterations> state
            int headBlockDepth, headBlockKind; // 1 = transliteration, 2 = translation
            int activeBlockScore = -1, bestTranslitScore = -1, bestTransScore = -1;
            int headTextDepth;
            String headForKey = "";
            final StringBuilder headText = new StringBuilder();
            final ArrayList<Lyrics.Word> headWords = new ArrayList<>();
            final ArrayDeque<Span> headSpans = new ArrayDeque<>();
            boolean headPendingSpace;

            Row row;
            boolean pendingSpace;
            final ArrayDeque<Span> spans = new ArrayDeque<>();

            @Override public void startElement(String uri, String local, String q, Attributes a) {
                String name = tag(local, q);
                if (++depth > 20) throw new IllegalArgumentException("XML depth");
                if (depth == 1) {
                    if (!name.equals("tt")) throw new IllegalArgumentException("Not TTML");
                    String rl = attrByLocal(a, "lang");
                    rootLang = rl == null ? "" : rl.trim();
                }
                if (skipDepth > 0) return;

                if (name.equals("body")) {
                    bodyDepth = depth;
                    if (a.getValue("dur") != null) {
                        long declared = time(a.getValue("dur"));
                        if (Math.abs(declared - duration) > bodyTolerance
                                && !(exactRecording && declared >= duration && declared - duration <= 5000)) {
                            throw new IllegalArgumentException("Different recording duration");
                        }
                    }
                    return;
                }

                // Parse <head><metadata><sourceMetadata><translations> & <transliterations>
                if (bodyDepth == 0) {
                    if (headBlockDepth == 0) {
                        if (name.equals("transliteration")) {
                            int sc = scoreTranslitLang(attrByLocal(a, "lang"));
                            if (sc >= bestTranslitScore) {
                                if (sc > bestTranslitScore) {
                                    headRomaji.clear();
                                    bestTranslitScore = sc;
                                }
                                headBlockDepth = depth;
                                headBlockKind = 1;
                                activeBlockScore = sc;
                            }
                        } else if (name.equals("translation")) {
                            int sc = scoreTranslationLang(attrByLocal(a, "lang"), rootLang);
                            if (sc > 0 && sc >= bestTransScore) {
                                if (sc > bestTransScore) {
                                    headTranslations.clear();
                                    bestTransScore = sc;
                                }
                                headBlockDepth = depth;
                                headBlockKind = 2;
                                activeBlockScore = sc;
                            }
                        }
                    } else if (headTextDepth == 0 && name.equals("text")) {
                        String fk = attrByLocal(a, "for");
                        if (fk != null && !fk.trim().isEmpty() && headRomaji.size() < 2048 && headTranslations.size() < 2048) {
                            headTextDepth = depth;
                            headForKey = fk.trim();
                            headText.setLength(0);
                            headWords.clear();
                            headSpans.clear();
                            headPendingSpace = false;
                        }
                    } else if (headTextDepth > 0 && name.equals("span")) {
                        if (headPendingSpace) {
                            headPendingSpace = false;
                            if (headText.length() > 0 && !Character.isWhitespace(headText.charAt(headText.length() - 1))) {
                                headText.append(' ');
                            }
                        }
                        long sStart = -1L, sEnd = -1L;
                        try {
                            String bAttr = a.getValue("begin"), eAttr = a.getValue("end"), dAttr = a.getValue("dur");
                            if (bAttr != null) sStart = time(bAttr);
                            if (eAttr != null) sEnd = time(eAttr);
                            else if (sStart >= 0 && dAttr != null) sEnd = sStart + time(dAttr);
                        } catch (IllegalArgumentException ignored) {
                            sStart = -1L;
                        }
                        if (sStart >= 0 && sEnd >= sStart) {
                            for (Span parent : headSpans) parent.child = true;
                            headSpans.push(new Span(depth, headText.length(), sStart, sEnd));
                        }
                    } else if (headTextDepth > 0 && name.equals("br")) {
                        headPendingSpace = false;
                        if (headText.length() > 0 && headText.length() < 512) headText.append(' ');
                    }
                    return;
                }

                // Inside <body>
                if (inlineRoleDepth > 0) {
                    if (name.equals("br")) {
                        StringBuilder sb = inlineRoleKind == 1 ? row.inlineRomaji : row.inlineTranslation;
                        if (sb.length() > 0 && sb.length() < 512) sb.append(' ');
                        inlinePendingSpace = false;
                    }
                    return;
                }

                String roleVal = attrByLocal(a, "role");
                if (roleVal != null) {
                    if ("x-bg".equals(roleVal)) {
                        skipDepth = depth;
                        return;
                    }
                    if ("x-transliteration".equals(roleVal)) {
                        if (row != null) {
                            inlineRoleDepth = depth;
                            inlineRoleKind = 1;
                            inlinePendingSpace = row.inlineRomaji.length() > 0;
                        } else {
                            skipDepth = depth;
                        }
                        return;
                    }
                    if ("x-translation".equals(roleVal)) {
                        if (row != null) {
                            inlineRoleDepth = depth;
                            inlineRoleKind = 2;
                            inlinePendingSpace = row.inlineTranslation.length() > 0;
                        } else {
                            skipDepth = depth;
                        }
                        return;
                    }
                }

                if (name.equals("p")) {
                    if (row != null) throw new IllegalArgumentException("Nested lyric line");
                    long pStart = time(a.getValue("begin"));
                    String pEndAttr = a.getValue("end"), pDurAttr = a.getValue("dur");
                    long pEnd = pEndAttr != null ? time(pEndAttr) : pDurAttr != null ? pStart + time(pDurAttr) : -1L;
                    if (pEnd < 0) throw new IllegalArgumentException("Missing time");
                    row = new Row(pStart, pEnd, attrByLocal(a, "key"));
                    spans.clear();
                    pendingSpace = false;
                } else if (row != null && name.equals("span")) {
                    if (pendingSpace) {
                        pendingSpace = false;
                        if (row.text.length() > 0) {
                            char prev = row.text.charAt(row.text.length() - 1);
                            if (!Character.isWhitespace(prev) && !isCjkOrKana(prev)) {
                                row.text.append(' ');
                                if (row.text.length() > 512) throw new IllegalArgumentException("Lyric line too long");
                            }
                        }
                    }
                    long start = a.getValue("begin") == null ? -1 : time(a.getValue("begin"));
                    String sEndAttr = a.getValue("end"), sDurAttr = a.getValue("dur");
                    long end = sEndAttr != null ? time(sEndAttr)
                        : (start >= 0 && sDurAttr != null ? start + time(sDurAttr) : row.end);
                    if (start >= 0) for (Span parent : spans) parent.child = true;
                    spans.push(new Span(depth, row.text.length(), start, end));
                } else if (row != null && name.equals("br")) {
                    pendingSpace = false;
                    row.text.append('\n');
                }
            }

            @Override public void characters(char[] chars, int start, int length) {
                if (skipDepth > 0) return;

                if (bodyDepth == 0) {
                    if (headTextDepth > 0 && headText.length() < 512) {
                        String piece = new String(chars, start, length);
                        if (piece.trim().isEmpty()) {
                            if (headText.length() > 0 && !Character.isWhitespace(headText.charAt(headText.length() - 1))) {
                                headPendingSpace = true;
                            }
                            return;
                        }
                        if (headPendingSpace) {
                            headPendingSpace = false;
                            if (headText.length() > 0
                                    && !Character.isWhitespace(headText.charAt(headText.length() - 1))
                                    && !Character.isWhitespace(piece.charAt(0))) {
                                headText.append(' ');
                            }
                        }
                        int room = 512 - headText.length();
                        headText.append(piece.length() <= room ? piece : piece.substring(0, room));
                    }
                    return;
                }

                if (inlineRoleDepth > 0 && row != null) {
                    StringBuilder sb = inlineRoleKind == 1 ? row.inlineRomaji : row.inlineTranslation;
                    if (sb.length() < 512) {
                        String piece = new String(chars, start, length);
                        if (piece.trim().isEmpty()) {
                            if (sb.length() > 0 && !Character.isWhitespace(sb.charAt(sb.length() - 1))) {
                                inlinePendingSpace = true;
                            }
                            return;
                        }
                        if (inlinePendingSpace) {
                            inlinePendingSpace = false;
                            if (sb.length() > 0
                                    && !Character.isWhitespace(sb.charAt(sb.length() - 1))
                                    && !Character.isWhitespace(piece.charAt(0))) {
                                sb.append(' ');
                            }
                        }
                        int room = 512 - sb.length();
                        sb.append(piece.length() <= room ? piece : piece.substring(0, room));
                    }
                    return;
                }

                if (row == null) return;
                String text = new String(chars, start, length);
                if (text.trim().isEmpty() && (pendingSpace || text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0)) {
                    if (spans.isEmpty() && row.text.length() > 0 && !Character.isWhitespace(row.text.charAt(row.text.length() - 1))) {
                        pendingSpace = true;
                    }
                    return;
                }
                if (pendingSpace) {
                    pendingSpace = false;
                    if (row.text.length() > 0 && !text.isEmpty()
                            && !Character.isWhitespace(row.text.charAt(row.text.length() - 1))
                            && !Character.isWhitespace(text.charAt(0))
                            && !isCjkOrKana(row.text.charAt(row.text.length() - 1))
                            && !isCjkOrKana(text.charAt(0))) {
                        row.text.append(' ');
                    }
                }
                row.text.append(text);
                if (row.text.length() > 512) throw new IllegalArgumentException("Lyric line too long");
            }

            @Override public void endElement(String uri, String local, String q) {
                String name = tag(local, q);
                if (skipDepth > 0) {
                    if (depth == skipDepth) skipDepth = 0;
                    depth--;
                    return;
                }
                if (bodyDepth == 0) {
                    if (headTextDepth > 0) {
                        if (name.equals("span") && !headSpans.isEmpty() && headSpans.peek().depth == depth) {
                            Span sp = headSpans.pop();
                            if (!sp.child && headText.length() > sp.from && headWords.size() < 256) {
                                if (headWords.isEmpty() || sp.start >= headWords.get(headWords.size() - 1).end - 60L) {
                                    long adjStart = headWords.isEmpty() ? sp.start
                                        : Math.max(sp.start, headWords.get(headWords.size() - 1).end);
                                    long adjEnd = Math.max(adjStart, sp.end);
                                    headWords.add(new Lyrics.Word(sp.from, headText.length(), adjStart, adjEnd));
                                }
                            }
                        } else if (depth == headTextDepth) {
                            String raw = headText.toString();
                            int lead = 0, tail = raw.length();
                            while (lead < tail && Character.isWhitespace(raw.charAt(lead))) lead++;
                            while (tail > lead && Character.isWhitespace(raw.charAt(tail - 1))) tail--;
                            String trimmed = raw.substring(lead, tail);
                            if (!trimmed.isEmpty() && !headForKey.isEmpty()) {
                                if (headBlockKind == 1) {
                                    Lyrics.Word[] wArr = null;
                                    if (!headWords.isEmpty()) {
                                        ArrayList<Lyrics.Word> shifted = new ArrayList<>(headWords.size());
                                        for (Lyrics.Word w : headWords) {
                                            int nf = Math.max(0, w.from - lead);
                                            int nt = Math.min(trimmed.length(), w.to - lead);
                                            if (nt > nf) shifted.add(new Lyrics.Word(nf, nt, w.start, w.end));
                                        }
                                        if (!shifted.isEmpty()) wArr = shifted.toArray(new Lyrics.Word[0]);
                                    }
                                    if (!headRomaji.containsKey(headForKey)) {
                                        headRomaji.put(headForKey, new HeadEntry(trimmed, wArr));
                                    }
                                } else if (headBlockKind == 2) {
                                    if (!headTranslations.containsKey(headForKey)) {
                                        headTranslations.put(headForKey, trimmed);
                                    }
                                }
                            }
                            headTextDepth = 0;
                            headForKey = "";
                        }
                    } else if (headBlockDepth > 0 && depth == headBlockDepth) {
                        headBlockDepth = 0;
                        headBlockKind = 0;
                        activeBlockScore = -1;
                    }
                    depth--;
                    return;
                }

                if (inlineRoleDepth > 0) {
                    if (depth == inlineRoleDepth) {
                        inlineRoleDepth = 0;
                        inlineRoleKind = 0;
                        inlinePendingSpace = false;
                    }
                    depth--;
                    return;
                }

                if (row != null && name.equals("span") && !spans.isEmpty() && spans.peek().depth == depth) {
                    Span span = spans.pop();
                    if (span.start >= 0 && !span.child && row.text.length() > span.from) {
                        if (++wordCount > 8192) throw new IllegalArgumentException("Too many segments");
                        if (span.start < row.start || span.end < span.start || span.end > row.end
                                || !row.words.isEmpty() && span.start < row.words.get(row.words.size() - 1).end)
                            throw new IllegalArgumentException("Invalid segment order/range");
                        row.words.add(new Lyrics.Word(span.from, row.text.length(), span.start, span.end));
                    }
                } else if (row != null && name.equals("p")) {
                    pendingSpace = false;
                    total += row.text.length();
                    if (total > 65536 || rows.size() >= 2048 || row.end > maxAllowedEnd) throw new IllegalArgumentException("Lyric bounds");
                    if (!row.text.toString().trim().isEmpty() && !rows.containsKey(row.start)) rows.put(row.start, row);
                    row = null;
                }
                if (depth == bodyDepth) bodyDepth = 0;
                depth--;
            }
        });

        Lyrics parsed = finishTtml(rows, headRomaji, headTranslations);
        if (LyricMatch.isTruncatedForDuration(parsed, duration))
            throw new IllegalArgumentException("Truncated short-version lyrics");
        return parsed;
    }

    static Lyrics qrc(String xml, String title, String artist, long duration) {
        final String[] content = {null};
        xml(xml, new DefaultHandler() {
            int depth;
            @Override public void startElement(String uri, String local, String q, Attributes a) {
                if (++depth > 12) throw new IllegalArgumentException("QRC depth");
                if (tag(local, q).equals("Lyric_1")) content[0] = a.getValue("LyricContent");
            }
            @Override public void endElement(String u, String l, String q) { depth--; }
        });
        if (content[0] == null || content[0].length() > 65536) throw new IllegalArgumentException("Missing QRC body");
        long offsetMs = parseAndValidateHeaders(content[0], title, artist);
        TreeMap<Long, Row> rows = new TreeMap<>();
        Matcher headers = QLINE.matcher(content[0]);
        ArrayList<int[]> bounds = new ArrayList<>();
        ArrayList<long[]> times = new ArrayList<>();
        while (headers.find()) {
            if (bounds.size() >= 2048) throw new IllegalArgumentException("Too many QRC lines");
            bounds.add(new int[]{headers.start(), headers.end()});
            times.add(new long[]{integer(headers.group(1)), integer(headers.group(2))});
        }
        int wordCount = 0;
        for (int i = 0; i < bounds.size(); i++) {
            long[] timing = times.get(i);
            long rawStart = timing[0];
            long rawLineEnd = timing[1] > 0 ? rawStart + timing[1] : i + 1 < times.size() ? times.get(i + 1)[0] : duration + Math.max(0L, offsetMs);
            long lineStart = Math.max(0L, rawStart - offsetMs);
            long lineEnd = Math.max(lineStart, rawLineEnd - offsetMs);
            Row row = new Row(lineStart, lineEnd, "");
            if (row.end > duration + 2000) throw new IllegalArgumentException("Different recording duration");
            String body = content[0].substring(bounds.get(i)[1], i + 1 < bounds.size() ? bounds.get(i + 1)[0] : content[0].length());
            Matcher words = QWORD.matcher(body);
            int end = 0;
            while (words.find()) {
                String text = body.substring(end, words.start());
                int from = row.text.length();
                row.text.append(text);
                long rawWStart = integer(words.group(1));
                long rawWFinish = rawWStart + integer(words.group(2));
                long start = Math.max(0L, rawWStart - offsetMs);
                long finish = Math.max(start, rawWFinish - offsetMs);
                if (++wordCount > 8192 || start < row.start || finish > row.end
                        || !row.words.isEmpty() && start < row.words.get(row.words.size() - 1).end)
                    throw new IllegalArgumentException("Invalid QRC segment");
                if (!text.isEmpty()) row.words.add(new Lyrics.Word(from, row.text.length(), start, finish));
                end = words.end();
            }
            if (!body.substring(end).trim().isEmpty()) throw new IllegalArgumentException("Untimed QRC tail");
            String text = row.text.toString();
            if (text.length() > 512) throw new IllegalArgumentException("QRC line too long");
            if (!text.trim().isEmpty() && !CREDIT.matcher(text.trim()).matches() && !Lyrics.sameTrack(text.trim(), title)
                    && !Lyrics.sameTrack(text.trim(), artist) && !rows.containsKey(row.start)) rows.put(row.start, row);
        }
        Lyrics parsed = finish(rows);
        if (LyricMatch.isTruncatedForDuration(parsed, duration))
            throw new IllegalArgumentException("Truncated short-version lyrics");
        return parsed;
    }

    private static long parseAndValidateHeaders(String content, String title, String artist) {
        long offsetMs = 0L;
        Matcher metadata = HEADER.matcher(content);
        while (metadata.find()) {
            String key = metadata.group(1), text = metadata.group(2).trim();
            if (text.isEmpty()) continue;
            if (key.equalsIgnoreCase("ti") && !Lyrics.sameTrack(text, title)
                    || key.equalsIgnoreCase("ar") && !Lyrics.sameTrack(text, artist)) {
                throw new IllegalArgumentException("QRC identity/offset");
            }
            if (key.equalsIgnoreCase("offset")) {
                try {
                    long parsed = Long.parseLong(text);
                    if (Math.abs(parsed) > 30000L) throw new IllegalArgumentException("QRC offset bounds");
                    offsetMs = parsed;
                } catch (NumberFormatException badOffset) {
                    throw new IllegalArgumentException("QRC identity/offset", badOffset);
                }
            }
        }
        return offsetMs;
    }

    static Lyrics kugou(String value, String title, String artist, long duration) {
        parseAndValidateHeaders(value, title, artist);
        Lyrics parsed = Lyrics.parse(value);
        if (parsed.size() > 0 && (parsed.startAt(parsed.size() - 1) > duration + 2000 || LyricMatch.isTruncatedForDuration(parsed, duration)))
            throw new IllegalArgumentException("Different recording duration");
        return parsed;
    }

    private static Lyrics finishTtml(TreeMap<Long, Row> rows,
                                     Map<String, HeadEntry> headRomaji,
                                     Map<String, String> headTranslations) {
        Lyrics base = finish(rows);
        int n = rows.size();
        String[] romajiArr = new String[n];
        Lyrics.Word[][] romajiWordsArr = new Lyrics.Word[n][];
        String[] transArr = new String[n];
        boolean anyRomaji = false, anyRomajiWords = false, anyTrans = false;
        int i = 0;
        for (Row row : rows.values()) {
            String mainLine = base.at(i);
            HeadEntry hRo = (!row.key.isEmpty() && headRomaji != null) ? headRomaji.get(row.key) : null;
            String ro = hRo != null ? hRo.text : row.inlineRomaji.toString().trim();
            if (!ro.isEmpty() && !Lyrics.sameTrack(ro, mainLine)) {
                romajiArr[i] = ro;
                anyRomaji = true;
                if (hRo != null && hRo.words != null && hRo.words.length > 0) {
                    romajiWordsArr[i] = hRo.words;
                    anyRomajiWords = true;
                }
            } else {
                romajiArr[i] = "";
            }

            String tr = (!row.key.isEmpty() && headTranslations != null && headTranslations.containsKey(row.key))
                ? headTranslations.get(row.key) : row.inlineTranslation.toString().trim();
            if (!tr.isEmpty() && !Lyrics.sameTrack(tr, mainLine)
                    && (romajiArr[i].isEmpty() || !Lyrics.sameTrack(tr, romajiArr[i]))) {
                transArr[i] = tr;
                anyTrans = true;
            } else {
                transArr[i] = "";
            }
            i++;
        }
        if (anyRomaji) {
            base = base.withRomaji(romajiArr, anyRomajiWords ? romajiWordsArr : null, null);
        }
        if (anyTrans) {
            base = base.withTranslations(transArr);
        }
        return base;
    }

    private static Lyrics finish(TreeMap<Long, Row> rows) {
        if (rows.isEmpty()) throw new IllegalArgumentException("No timed lyrics");
        long[] times = new long[rows.size()];
        String[] text = new String[rows.size()];
        Lyrics.Word[][] words = new Lyrics.Word[rows.size()][];
        int i = 0, total = 0;
        for (Row row : rows.values()) {
            times[i] = row.start;
            text[i] = row.text.toString();
            total += text[i].length();
            words[i] = row.words.toArray(new Lyrics.Word[0]);
            i++;
        }
        if (total > 65536) throw new IllegalArgumentException("Lyrics size");
        return Lyrics.timed(times, text, words);
    }
}
