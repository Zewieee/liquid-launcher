package local.launcherfix;

import android.graphics.Paint;
import android.graphics.Typeface;

/** Verifies RubyLyricsView layout wrapping, karaoke prefix width, cascade curves, and VSync gate without Kuromoji. */
public final class RubyLayoutCheck {
    static int count;
    static void check(boolean ok, String name) {
        if (!ok) throw new AssertionError(name);
        count++;
    }

    public static void main(String[] args) throws Exception {
        Paint jpPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        jpPaint.setTypeface(Typeface.DEFAULT_BOLD);
        jpPaint.setTextSize(48f);
        Paint roPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        roPaint.setTypeface(Typeface.DEFAULT);
        roPaint.setTextSize(20f);

        // 1. Explicit ruby cell layout: non-overlapping romaji cells even when romaji is wider than single kanji.
        Lyrics.Ruby[] manualRubies = new Lyrics.Ruby[]{
            new Lyrics.Ruby(0, 1, "私", "watashi"),
            new Lyrics.Ruby(1, 2, "の", "no"),
            new Lyrics.Ruby(2, 3, "志", "kokorozashi")
        };
        RubyLyricsView.LineBlock narrowKanji = RubyLyricsView.measureBlock(
            "私の志", manualRubies, jpPaint, roPaint, 10f, 5f, 14f, 640, 4, null);
        check(narrowKanji.rows.length == 1, "single row wide width");
        RubyLyricsView.Cell[] cells = narrowKanji.rows[0].cells;
        for (int j = 0; j + 1 < cells.length; j++) {
            float rightEdge = cells[j].x + cells[j].cellW;
            check(rightEdge <= cells[j + 1].x + 0.05f, "no horizontal cell collision");
            if (!cells[j].romaji.isEmpty()) {
                check(cells[j].cellW >= cells[j].roW + 9.9f, "romaji min gap respected");
            }
        }

        // 2. Constrained width wrapping without dictionary rubies preserves codePoint sequence & stays within maxWidth.
        String longLine = "言えないことも全部したいよ可愛いその表情で";
        RubyLyricsView.LineBlock wrapped = RubyLyricsView.measureBlock(
            longLine, null, jpPaint, roPaint, 10f, 5f, 14f, 360, 4, null);
        check(wrapped.rows.length >= 2, "long Japanese line wraps cleanly");
        int expectedCp = 0;
        for (RubyLyricsView.VisualRow row : wrapped.rows) {
            check(!row.hasRomaji, "plain Japanese row has zero romaji baseline overhead");
            for (RubyLyricsView.Cell c : row.cells) {
                check(c.x + c.cellW <= 360.5f, "wrapped cell within maxWidth");
                check(c.cpStart == expectedCp, "contiguous codePoint start");
                expectedCp = c.cpEnd;
            }
        }
        check(expectedCp == longLine.codePointCount(0, longLine.length()), "all codePoints accounted for");

        // 3. Karaoke prefix width monotonic progression.
        float p0 = RubyLyricsView.prefixWidth("言えない", 0.0, jpPaint);
        float pHalf = RubyLyricsView.prefixWidth("言えない", 1.5, jpPaint);
        float pFull = RubyLyricsView.prefixWidth("言えない", 4.0, jpPaint);
        check(p0 == 0f && pHalf > 0f && pFull > pHalf && Math.abs(pFull - jpPaint.measureText("言えない")) < 0.5f,
            "karaoke prefix width monotonic and exact");

        // 4. Pure English line has zero romaji overhead height.
        Lyrics eng = Lyrics.parse("[00:01.00]Hello liquid glass world");
        check(eng.rubiesAt(0) == null, "pure English has null rubies");
        RubyLyricsView.LineBlock engBlock = RubyLyricsView.measureBlock(
            eng.at(0), eng.rubiesAt(0), jpPaint, roPaint, 10f, 5f, 14f, 640, 4, null);
        check(engBlock.rows.length == 1 && !engBlock.rows[0].hasRomaji, "English row compact height");

        // 5. Animation curves: staggered cascade order, monotonic non-overshooting bounds, C1 word lift, VSync gate.
        check(RubyLyricsView.cascadeProgress(0f, -1) == 0f && RubyLyricsView.cascadeProgress(0f, 0) == 0f
            && RubyLyricsView.cascadeProgress(0f, 3) == 0f, "cascade starts at 0");
        check(RubyLyricsView.cascadeProgress(1f, -1) == 1f && RubyLyricsView.cascadeProgress(1f, 0) == 1f
            && RubyLyricsView.cascadeProgress(1f, 4) == 1f, "cascade settles at 1");
        float cMinus1 = RubyLyricsView.cascadeProgress(0.35f, -1);
        float c0 = RubyLyricsView.cascadeProgress(0.35f, 0);
        float c1 = RubyLyricsView.cascadeProgress(0.35f, 1);
        float c2 = RubyLyricsView.cascadeProgress(0.35f, 2);
        check(cMinus1 > c0 && c0 > c1 && c1 > c2, "staggered cascade ripple order");
        float prev = 0f;
        for (int step = 0; step <= 20; step++) {
            float cur = RubyLyricsView.cascadeProgress(step / 20f, 1);
            check(cur >= prev && cur <= 1.0001f, "cascade strictly monotonic without overshoot");
            prev = cur;
        }
        check(RubyLyricsView.wordLiftFraction(Double.NaN, 0, 2) == 0f, "untimed lift 0");
        check(RubyLyricsView.wordLiftFraction(0.0, 0, 2) == 0f, "unsung lift 0");
        float peakLift = RubyLyricsView.wordLiftFraction(1.1, 0, 2);
        float settledLift = RubyLyricsView.wordLiftFraction(2.0, 0, 2);
        check(peakLift > settledLift && Math.abs(settledLift - 0.78f) < 0.001f, "word lift peaks then settles smoothly");
        String timedYaml = "version: '1.0'\nmetadata: {title: Song, artist: Artist}\nlines:\n"
            + "- text: 'Hello world'\n  start_ms: 1000\n  end_ms: 5000\n  words:\n"
            + "  - {text: 'Hello ', start_ms: 1000, end_ms: 2000}\n"
            + "  - {text: world, start_ms: 3500, end_ms: 4500}\n";
        Lyrics timed = TimedLyrics.parse(timedYaml, "Song", "Artist");
        check(timed.isActivelySweeping(0, 1500), "60fps VSync active mid-word");
        check(!timed.isActivelySweeping(0, 2700), "60fps VSync sleeps in long gap");
        check(!timed.isActivelySweeping(0, 4800), "60fps VSync sleeps after last word");
        check(!eng.isActivelySweeping(0, 1500), "60fps VSync disabled on line-only lyrics");

        System.out.println("RUBY_LAYOUT_CHECK_OK cases=" + count);
    }
}
