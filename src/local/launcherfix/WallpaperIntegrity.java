package local.launcherfix;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.security.MessageDigest;

/**
 * Imported wallpapers live in app-specific external storage, which other apps holding the legacy
 * storage permission can rewrite on this Android 10 TV. A fingerprint kept in internal storage
 * (size, mtime and a hash of the first and last MiB) makes such a swap detectable:
 * {@link #quickCheck} is a stat-only check for the UI-thread rotation, {@link #deepCheck} re-hashes
 * right before a file is handed to a decoder. Files imported before this existed are recorded on
 * first deep check (trust on first use).
 */
final class WallpaperIntegrity {
    private static final String PREFS = "wallpaper_integrity";
    private static final int EDGE = 1024 * 1024;

    private WallpaperIntegrity() {}

    static void record(Context context, File file) {
        if (context == null || file == null || !file.isFile()) return;
        try {
            String hash = hash(file);
            prefs(context).edit().putString(file.getAbsolutePath(),
                file.length() + ":" + file.lastModified() + ":" + hash).apply();
        } catch (IOException error) {
            Log.w("WallpaperIntegrity", "Cannot fingerprint " + file.getName(), error);
        }
    }

    /** Cheap stat check; true when unknown (not yet recorded) or unchanged. */
    static boolean quickCheck(Context context, File file) {
        if (context == null || file == null) return true;
        String[] rec = split(prefs(context).getString(file.getAbsolutePath(), null));
        if (rec == null) return true;
        boolean same = file.length() == parse(rec[0]) && file.lastModified() == parse(rec[1]);
        if (!same) Log.w("WallpaperIntegrity", "Wallpaper changed outside the launcher: " + file.getName());
        return same;
    }

    /** Content check before decoding (worker thread). Records unknown files. */
    static boolean deepCheck(Context context, File file) {
        if (context == null || file == null || !file.isFile()) return false;
        SharedPreferences prefs = prefs(context);
        String key = file.getAbsolutePath();
        String[] rec = split(prefs.getString(key, null));
        if (rec == null) {
            record(context, file);
            return true;
        }
        try {
            if (file.length() != parse(rec[0])) return fail(file);
            String hash = hash(file);
            if (!hash.equals(rec[2])) return fail(file);
            if (file.lastModified() != parse(rec[1])) {
                // Same bytes, new timestamp (e.g. restored copy): refresh the fingerprint.
                prefs.edit().putString(key, file.length() + ":" + file.lastModified() + ":" + hash).apply();
            }
            return true;
        } catch (IOException error) {
            return fail(file);
        }
    }

    static void forget(Context context, File file) {
        if (context != null && file != null) prefs(context).edit().remove(file.getAbsolutePath()).apply();
    }

    private static boolean fail(File file) {
        Log.w("WallpaperIntegrity", "Refusing modified wallpaper " + file.getName());
        return false;
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String[] split(String value) {
        if (value == null) return null;
        String[] parts = value.split(":", 3);
        return parts.length == 3 ? parts : null;
    }

    private static long parse(String value) {
        try { return Long.parseLong(value); } catch (NumberFormatException bad) { return Long.MIN_VALUE; }
    }

    static String hash(File file) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long length = raf.length();
            byte[] buffer = new byte[64 * 1024];
            readRange(raf, digest, buffer, 0, Math.min(EDGE, length));
            if (length > EDGE) {
                long tail = Math.max(EDGE, length - EDGE);
                readRange(raf, digest, buffer, tail, length - tail);
            }
            digest.update(Long.toString(length).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            StringBuilder hex = new StringBuilder(64);
            for (byte b : digest.digest()) hex.append(Character.forDigit((b >> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IOException(impossible);
        }
    }

    private static void readRange(RandomAccessFile raf, MessageDigest digest, byte[] buffer, long from, long count)
            throws IOException {
        raf.seek(from);
        long left = count;
        while (left > 0) {
            int n = raf.read(buffer, 0, (int) Math.min(buffer.length, left));
            if (n < 0) throw new IOException("Truncated wallpaper");
            digest.update(buffer, 0, n);
            left -= n;
        }
    }

    /** True when both files have identical bytes (sizes compared first). */
    static boolean sameContent(File a, File b) throws IOException {
        if (a.length() != b.length()) return false;
        try (java.io.InputStream x = new java.io.BufferedInputStream(new java.io.FileInputStream(a), 64 * 1024);
             java.io.InputStream y = new java.io.BufferedInputStream(new java.io.FileInputStream(b), 64 * 1024)) {
            byte[] bx = new byte[64 * 1024], by = new byte[64 * 1024];
            while (true) {
                int nx = readFully(x, bx), ny = readFully(y, by);
                if (nx != ny) return false;
                if (nx <= 0) return true;
                for (int i = 0; i < nx; i++) if (bx[i] != by[i]) return false;
            }
        }
    }

    private static int readFully(java.io.InputStream in, byte[] buf) throws IOException {
        int off = 0;
        while (off < buf.length) {
            int n = in.read(buf, off, buf.length - off);
            if (n < 0) break;
            off += n;
        }
        return off;
    }
}
