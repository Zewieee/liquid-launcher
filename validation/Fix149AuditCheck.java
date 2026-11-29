package local.launcherfix;

import android.graphics.Bitmap;
import android.media.MediaMetadata;
import android.media.session.PlaybackState;
import android.os.Looper;
import com.gathin.tvhome.IconMaterialRenderer$Plate;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.json.JSONObject;

/**
 * Isolated ART verification suite for fix.149 codebase-wide bugfixes and dead-code removal.
 */
public final class Fix149AuditCheck {
    private static int cases;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix149AuditCheck failed: " + msg);
        cases++;
    }

    public static void main(String[] args) throws Exception {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();

        // 1. Dead class DepthMotionMath removed cleanly
        boolean depthRemoved = false;
        try {
            Class.forName("local.launcherfix.DepthMotionMath");
        } catch (ClassNotFoundException expected) {
            depthRemoved = true;
        }
        check(depthRemoved, "dead class DepthMotionMath removed");

        // 2. TimedLyrics: unquoted float version: 1.0 and null optional keys accepted; 2.0 still rejected
        String yamlFloat = "version: 1.0\nmetadata: {title: Song, artist: Artist, offset_ms: null}\nlines:\n"
            + "- text: 'Hello world'\n  start_ms: 1000\n  end_ms: null\n  words:\n"
            + "  - {text: 'Hello ', start_ms: 1000, end_ms: null}\n"
            + "  - {text: world, start_ms: 2000, end_ms: 3000}\n";
        Lyrics timed = TimedLyrics.parse(yamlFloat, "Song", "Artist");
        check(timed.size() == 1 && "Hello world".equals(timed.at(0)), "TimedLyrics accepts unquoted 1.0 & null end_ms");
        boolean rejectedV2 = false;
        try {
            TimedLyrics.parse(yamlFloat.replace("version: 1.0", "version: 2.0"), "Song", "Artist");
        } catch (IllegalArgumentException expected) {
            rejectedV2 = true;
        }
        check(rejectedV2, "TimedLyrics rejects unquoted 2.0");

        // 3. ExtraLyricSources: jsonText null-safety & stripKugouNoise head/tail fixes
        JSONObject jnull = new JSONObject("{\"a\":null,\"b\":\"ok\"}");
        check("".equals(ExtraLyricSources.jsonText(jnull, "a")), "jsonText turns JSON null into empty string");
        check("ok".equals(ExtraLyricSources.jsonText(jnull, "b")), "jsonText preserves non-null string");
        check("".equals(ExtraLyricSources.jsonText(null, "b")), "jsonText handles null JSONObject");

        String kugouLrc = "\uFEFF[00:00.00]作词：Test\n[00:01.00]作曲：Test\n[00:05.00]First real lyric\n"
            + "[00:10.00]Producer: spoken bridge line\n[00:15.00]Second real lyric\n"
            + "[00:20.00]混音：Engineer\n[00:22.00]母带：Master\n";
        String cleanedKugou = ExtraLyricSources.stripKugouNoise(kugouLrc);
        check(cleanedKugou.contains("First real lyric"), "stripKugouNoise preserves early real lyric before mid-song match");
        check(cleanedKugou.contains("Second real lyric"), "stripKugouNoise preserves body lyric");
        check(!cleanedKugou.contains("作词") && !cleanedKugou.contains("作曲"), "stripKugouNoise strips contiguous leading credits");
        check(!cleanedKugou.contains("混音") && !cleanedKugou.contains("母带"), "stripKugouNoise strips ALL contiguous trailing credits");

        // 4. Lyrics.parse BOM + [offset:] + null safety + startAt bounds
        Lyrics bomLrc = Lyrics.parse("\uFEFF[offset:500]\n[00:02.00]Line one\n[00:05.00]Line two\n");
        check(bomLrc != null && bomLrc.size() == 2 && "Line one".equals(bomLrc.at(0)), "Lyrics.parse strips BOM on line 0");
        check(bomLrc.startAt(0) == 1500L, "Lyrics.parse applies [offset:500]");
        check(bomLrc.startAt(-1) == -1L && bomLrc.startAt(99) == -1L, "Lyrics.startAt bounds-safe");
        check(!Lyrics.sameTrack(null, "Song") && !Lyrics.sameTrack("Song", null), "Lyrics.sameTrack null-safe");
        Lyrics nullElrc = EnhancedLrc.parse(null, 60_000L);
        check(nullElrc != null && nullElrc.size() == 0, "EnhancedLrc.parse null-safe");
        Lyrics bomElrc = EnhancedLrc.parse("\uFEFF[00:01.00]<00:01.00>Hi <00:01.50>there\n", 60_000L);
        check(bomElrc != null && bomElrc.size() == 1 && "Hi there".equals(bomElrc.at(0)), "EnhancedLrc strips BOM");

        // 5. ProviderLyrics.ttml: dur attribute, MV tolerance alignment, newline space between spans
        String ttml = "<tt xmlns=\"http://www.w3.org/ns/ttml\">"
            + "<body dur=\"00:03:28.000\"><div>"
            + "<p begin=\"00:00:01.000\" dur=\"00:00:03.000\">"
            + "<span begin=\"00:00:01.000\" end=\"00:00:02.000\">Hello</span>\n  "
            + "<span begin=\"00:00:02.000\" end=\"00:00:04.000\">world</span>"
            + "</p>"
            + "<p begin=\"00:03:21.000\" end=\"00:03:25.000\">Tail MV vocal</p>"
            + "</div></body></tt>";
        Lyrics ttmlParsed = ProviderLyrics.ttml(ttml, 200_000L, true);
        check(ttmlParsed != null && ttmlParsed.size() == 2, "TTML accepts dur attr and +10s MV tail");
        check("Hello world".equals(ttmlParsed.at(0)), "TTML preserves inter-span space across pretty-printed newline");

        // 6. LyricMatch: pure-Kanji dedup & non-greedy CV strip & null-safe searchTitle
        LyricMatch matcher = new LyricMatch();
        check("怪物".equals(matcher.dedupeBilingualTitle("怪物 - Kaibutsu")),
            "pure-Kanji bilingual title deduplicated");
        check("白日".equals(matcher.dedupeBilingualTitle("白日 – Hakujitsu")),
            "en-dash pure-Kanji bilingual title deduplicated");
        String strippedArtist = LyricMatch.stripArtistNoise("A (CV. X) & B (CV. Y)");
        check(strippedArtist.contains("A") && strippedArtist.contains("B") && !strippedArtist.contains("CV"),
            "stripArtistNoise non-greedy preserves second artist");
        check("Song".equals(LyricMatch.searchTitle("Song", null)), "searchTitle null-safe artist");

        // 7. JapaneseRomaji: sokuon doesn't double punctuation
        Lyrics jpPunct = JapaneseRomaji.convert(Lyrics.parse("[00:01.00]あっ！"));
        check(jpPunct != null && jpPunct.romajiAt(0) != null && !jpPunct.romajiAt(0).contains("!!"),
            "sokuon does not double punctuation");

        // 8. LiveLyrics.retryDelay capped at <= 300_000ms
        long capped = LiveLyrics.retryDelay("999999999", 1_700_000_000_000L);
        check(capped > 0L && capped <= 300_000L, "retryDelay numeric seconds capped at 5 minutes");

        // 9. AppLiveLyrics: disconnected update never emits & empty sanitized track change clears
        final Lyrics[] lastAppLyrics = new Lyrics[1];
        AppLiveLyrics appLive = new AppLiveLyrics(false, (lyr, idx, active) -> lastAppLyrics[0] = lyr);
        appLive.update(false, "com.music.bitchord.tv", "BitChord", "Song", "Artist", "", 60_000L, "stale line");
        check(lastAppLyrics[0] == null, "AppLiveLyrics does not emit while disconnected");
        appLive.update(true, "com.music.bitchord.tv", "BitChord", "Song A", "Artist", "", 60_000L, "Hello world");
        check(lastAppLyrics[0] != null, "AppLiveLyrics emits while connected");
        appLive.update(true, "com.music.bitchord.tv", "BitChord", "Song B", "Artist", "", 60_000L, "   \t ");
        check(lastAppLyrics[0] == null, "AppLiveLyrics clears stale lyrics on track change with blank sanitized lyric");
        appLive.close();

        // 10. YouTubeTrack trailing slash & :443 + MediaSources emoji stripping
        check("dQw4w9WgXcQ".equals(YouTubeTrack.extract("org.smarttube.beta", "https://youtu.be/dQw4w9WgXcQ/", "")),
            "YouTubeTrack accepts trailing slash");
        check("dQw4w9WgXcQ".equals(YouTubeTrack.extract("org.smarttube.beta", "https://www.youtube.com:443/watch?v=dQw4w9WgXcQ", "")),
            "YouTubeTrack accepts explicit :443 port");
        check("Hello lyric".equals(MediaSources.extractLiveLyric("🎵🎵 Hello lyric 🎶♬")),
            "MediaSources strips repeated leading/trailing music emojis");

        // 11. MochyMediaBrowser.snapshot extracts spotifyId for SystemMediaSessions
        MediaMetadata spMeta = new MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, "Track")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "Artist")
            .putString(MediaMetadata.METADATA_KEY_MEDIA_ID, "spotify:track:4cOdK2wGLETKBW3PvgPWqT")
            .putLong(MediaMetadata.METADATA_KEY_DURATION, 180_000L)
            .build();
        PlaybackState spState = new PlaybackState.Builder()
            .setState(PlaybackState.STATE_PLAYING, 12_000L, 1.0f)
            .build();
        String validId = "11111111111111111111111111111111";
        SpotifyMetadata.Response spSnap = MochyMediaBrowser.snapshot(
            spMeta, spState, validId, "", 128, "com.spotify.tv.android", "Spotify");
        check(spSnap != null && "4cOdK2wGLETKBW3PvgPWqT".equals(spSnap.spotifyId),
            "MochyMediaBrowser.snapshot extracts spotifyId");

        // 12. SystemMediaSessions.containsComponent matches both full and short syntax
        check(SystemMediaSessions.containsComponent("com.a/.B:com.gathin.tvhome.liquid/.GuardRevival",
            "com.gathin.tvhome.liquid/com.gathin.tvhome.liquid.GuardRevival"),
            "containsComponent matches short component syntax");
        check(SystemMediaSessions.containsComponent("com.gathin.tvhome.liquid/com.gathin.tvhome.GuardRevival",
            "com.gathin.tvhome.liquid/com.gathin.tvhome.GuardRevival"),
            "containsComponent matches full component syntax");

        // 13. WallpaperTheme.Tone value equality & WallpaperTransitionCrop fixes
        WallpaperTheme.Tone t1 = new WallpaperTheme.Tone(210f, 0.35f);
        WallpaperTheme.Tone t2 = new WallpaperTheme.Tone(210f, 0.35f);
        check(t1.equals(t2) && t1.hashCode() == t2.hashCode(), "WallpaperTheme.Tone implements value equality");
        check("Fade".equals(WallpaperTransitionCrop.label("fade", false))
            && "Mờ dần".equals(WallpaperTransitionCrop.label("fade", true)),
            "WallpaperTransitionCrop.label supports fade");
        WallpaperTransitionCrop.bind(0, null, null, null);
        cases++;

        // 14. FolderTiles.plan preserves unset docked=-1 & FolderOrder.expand skips visible keys
        FolderTiles.Plan plan = FolderTiles.plan(
            Collections.<String, Integer>emptyMap(), -1,
            Arrays.asList("com.game.one/A", "com.app.two/B"), 0,
            Collections.singletonMap("folder:f1", "com.game.one/A"));
        check(plan.docked == -1, "FolderTiles.plan preserves priorDocked=-1 when favoritePrefix=0");

        FolderOrder.Result expanded = FolderOrder.expand(
            Arrays.asList("folder:f1", "com.game.one/Shortcut"), 1,
            Arrays.asList("com.game.one/A", "com.game.one/Shortcut"),
            Collections.singletonMap("folder:f1", Collections.singletonList("com.game.one")));
        check(expanded.keys.equals(Arrays.asList("folder:f1", "com.game.one/A", "com.game.one/Shortcut")),
            "FolderOrder.expand does not pull visible key into folder slot");

        // 15. SearchMatcher null safety & GlassPolicy null safety
        check(!SearchMatcher.matches(null, "abc") && SearchMatcher.matches("youtube", null),
            "SearchMatcher.matches null-safe");
        GlassPolicy.pulse(null, 0.5f);
        cases++;

        // 16. FastPixelOps immutable bitmap safety + exact 0x00000000 on transparent pixels
        Bitmap immutable = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).copy(Bitmap.Config.ARGB_8888, false);
        Bitmap blurRes = FastPixelOps.blur(immutable);
        check(blurRes != null, "FastPixelOps.blur handles immutable bitmap safely");
        immutable.recycle();
        if (blurRes != immutable) blurRes.recycle();

        int[] px = new int[]{0x80FF1122, 0xFFFF0000};
        IconMaterialRenderer$Plate plate = new IconMaterialRenderer$Plate(true, 255, 17, 34);
        FastPixelOps.recolour(px, 2, 1, 0xFFFFFFFF, false, true, plate);
        check(px[0] == 0, "FastPixelOps.recolour sets zeroed-contrast pixel to exact 0x00000000");

        System.out.println("FIX149_AUDIT_CHECK_OK cases=" + cases);
    }
}
