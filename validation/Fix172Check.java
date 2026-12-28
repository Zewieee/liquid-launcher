package local.launcherfix;

import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Looper;

/** On-device ART verification suite for fix.172 (multi-skill audit remediations + Skia CJK cell metrics). */
public final class Fix172Check {
    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix172Check failed: " + msg);
    }

    public static void main(String[] args) throws Exception {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
        Fix172HostTest.main(new String[0]);

        Paint jpPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        jpPaint.setTypeface(Typeface.DEFAULT_BOLD);
        jpPaint.setTextSize(49f);
        Paint roPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        roPaint.setTypeface(Typeface.DEFAULT);
        roPaint.setTextSize(20f);

        // Verify CJK line without Kuromoji rubies builds per-character cells (enabling 60fps wave lift & spotlight)
        RubyLyricsView.LineBlock cjkBlock = RubyLyricsView.measureBlock(
            "誰もが目を奪われていく", null, jpPaint, roPaint, 10f, 5f, 14f, 640, 4, null);
        check(cjkBlock.rows.length == 1 && cjkBlock.rows[0].cells.length == 11,
            "11-char Japanese line builds 11 cells for per-character karaoke lift, got " + cjkBlock.rows[0].cells.length);

        // Verify mixed English + Japanese line wraps CJK characters onto row 1 instead of leaving row 1 half empty
        RubyLyricsView.LineBlock mixedBlock = RubyLyricsView.measureBlock(
            "I love you 誰もが目を奪われていく", null, jpPaint, roPaint, 10f, 5f, 14f, 480, 4, null);
        check(mixedBlock.rows.length >= 2 && mixedBlock.rows[0].cells.length > 6,
            "mixed English+Japanese fills row 1 with CJK glyphs before wrapping to row 2");

        System.out.println("FIX172_CHECK_OK");
    }
}
