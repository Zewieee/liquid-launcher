package local.launcherfix;

import android.content.Context;
import android.database.Cursor;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;

/** Shared collection filter and bounded, background-only image/MP4 import. */
public final class WallpaperMedia {
    private static final long IMAGE_LIMIT = 35L * 1024 * 1024;
    private static final long VIDEO_LIMIT = 256L * 1024 * 1024;

    private WallpaperMedia() {}

    public static boolean isVideo(File file) {
        return file != null && file.getName().toLowerCase(Locale.ROOT).endsWith(".mp4");
    }

    public static boolean accepts(File file) {
        if (file == null || !file.isFile() || file.isHidden()) return false;
        long size = file.length();
        if (size <= 0 || size > (isVideo(file) ? VIDEO_LIMIT : IMAGE_LIMIT)) return false;
        if (isVideo(file)) return true;
        String name = file.getName().toLowerCase(Locale.ROOT);
        return name.endsWith(".jpg") || name.endsWith(".jpeg")
            || name.endsWith(".png") || name.endsWith(".webp");
    }

    public static File legacy(Context context) {
        File file = new File(context.getFilesDir(), "live-wallpaper.mp4");
        return accepts(file) ? file : null;
    }

    /** The legacy settings activity applies this choice when Home resumes. */
    public static void publishImported(Context context, File file) {
        if (context == null || file == null) return;
        WallpaperCollectionHelper.invalidateCache();
        if (isVideo(file)) LiveWallpaperPicker.selectVideo(context, file);
        else LiveWallpaperPicker.selectImage(context);
        context.getSharedPreferences("wallpaper_collections", 0).edit()
            .putString("active_collection_id", "default").apply();
        context.getSharedPreferences("wallpaper_rotation", 0).edit()
            .putString("collection", WallpaperCollectionHelper.computeSignature(java.util.Collections.singletonList(file)))
            .putString("image", file.getName()).putLong("changed", System.currentTimeMillis()).apply();
        android.content.SharedPreferences settings = context.getSharedPreferences("launcher_settings", 0);
        long revision = settings.getLong("settings_revision", 0) + 1;
        settings.edit()
            .putString("wallpaper_choice", file.getAbsolutePath())
            .putLong("settings_revision", revision).apply();
    }

    static boolean isBlockedInternalPath(String canonicalPath, String dataCanon, String pkg) {
        if (canonicalPath == null || canonicalPath.isEmpty() || canonicalPath.indexOf('\0') >= 0) return true;
        if (dataCanon != null && !dataCanon.isEmpty()
                && (canonicalPath.equals(dataCanon) || canonicalPath.startsWith(dataCanon + "/"))) {
            return true;
        }
        if (pkg != null && !pkg.isEmpty()
                && (canonicalPath.equals("/data/data/" + pkg) || canonicalPath.startsWith("/data/data/" + pkg + "/"))) {
            return true;
        }
        return matchesDirPrefix(canonicalPath, "/data/data")
            || matchesDirPrefix(canonicalPath, "/data/user")
            || matchesDirPrefix(canonicalPath, "/data/user_de")
            || matchesDirPrefix(canonicalPath, "/data/system")
            || matchesDirPrefix(canonicalPath, "/data/misc")
            || matchesDirPrefix(canonicalPath, "/proc")
            || matchesDirPrefix(canonicalPath, "/sys")
            || matchesDirPrefix(canonicalPath, "/dev");
    }

    private static boolean matchesDirPrefix(String path, String prefix) {
        return path.equals(prefix) || path.startsWith(prefix + "/");
    }

    static boolean isAllowedLocalFilePath(String canonicalPath, String dataCanon, String pkg) {
        return canonicalPath != null && canonicalPath.startsWith("/")
            && !isBlockedInternalPath(canonicalPath, dataCanon, pkg);
    }

    /** True only for files directly inside the launcher's private wallpapers folder or legacy live-wallpaper.mp4. */
    static boolean isOwnedWallpaperPath(String fileCanon, String appWallsCanon, String legacyCanon) {
        if (fileCanon == null || fileCanon.isEmpty()) return false;
        if (legacyCanon != null && !legacyCanon.isEmpty() && fileCanon.equals(legacyCanon)) {
            return true;
        }
        if (appWallsCanon == null || appWallsCanon.isEmpty()) return false;
        String prefix = appWallsCanon.endsWith("/") ? appWallsCanon : (appWallsCanon + "/");
        if (!fileCanon.startsWith(prefix)) return false;
        String rest = fileCanon.substring(prefix.length());
        return !rest.isEmpty() && rest.indexOf('/') < 0 && rest.indexOf('\\') < 0;
    }

    static final class ImportResult {
        final File file;
        final boolean duplicate;

        ImportResult(File file, boolean duplicate) {
            this.file = file;
            this.duplicate = duplicate;
        }
    }

    public static File copy(Context context, Uri uri) throws IOException {
        return copyWithResult(context, uri).file;
    }

    static ImportResult copyWithResult(Context context, Uri uri) throws IOException {
        checkCancelled();
        if (uri == null) throw new IOException("Choose a local image or MP4 file");
        String scheme = uri.getScheme();
        if ("content".equals(scheme)) {
            try (android.os.ParcelFileDescriptor pfd = context.getContentResolver().openFileDescriptor(uri, "r")) {
                if (pfd == null) throw new IOException("Cannot read wallpaper");
                verifyNotAppInternalFd(context, pfd, false);
                try (InputStream source = new java.io.FileInputStream(pfd.getFileDescriptor())) {
                    return copyStreamToWallpapers(context, source, displayName(context, uri));
                }
            }
        }
        if ("file".equals(scheme)) {
            String authority = uri.getAuthority();
            String rawPath = uri.getPath();
            if ((authority != null && !authority.isEmpty()) || rawPath == null || rawPath.isEmpty()
                    || rawPath.indexOf('\0') >= 0) {
                throw new IOException("Choose a local image or MP4 file");
            }
            File target = new File(rawPath).getCanonicalFile();
            String pkg = context.getPackageName();
            File dataDir = context.getDataDir();
            String dataCanon = dataDir != null ? dataDir.getCanonicalPath() : ("/data/data/" + pkg);
            if (!isAllowedLocalFilePath(target.getPath(), dataCanon, pkg) || !target.isFile()) {
                throw new IOException("Refusing internal sandbox URI");
            }
            try (android.os.ParcelFileDescriptor pfd = android.os.ParcelFileDescriptor.open(
                    target, android.os.ParcelFileDescriptor.MODE_READ_ONLY)) {
                if (pfd == null) throw new IOException("Cannot read wallpaper");
                verifyNotAppInternalFd(context, pfd, true);
                try (InputStream source = new java.io.FileInputStream(pfd.getFileDescriptor())) {
                    return copyStreamToWallpapers(context, source, sanitizeName(target.getName()));
                }
            }
        }
        throw new IOException("Choose a local image or MP4 file");
    }

    static File copyStagedFile(Context context, File stagedFile, String rawDisplayName) throws IOException {
        return copyStagedWithResult(context, stagedFile, rawDisplayName).file;
    }

    static ImportResult copyStagedWithResult(Context context, File stagedFile, String rawDisplayName) throws IOException {
        checkCancelled();
        if (stagedFile == null || !stagedFile.isFile()) throw new IOException("Cannot read staged wallpaper");
        try (InputStream source = new java.io.FileInputStream(stagedFile)) {
            return copyStreamToWallpapers(context, source, sanitizeName(rawDisplayName));
        }
    }

    private static void verifyNotAppInternalFd(Context context, android.os.ParcelFileDescriptor pfd,
                                               boolean requireRegularFilePath) throws IOException {
        String pkg = context.getPackageName();
        File dataDir = context.getDataDir();
        String dataCanon = dataDir != null ? dataDir.getCanonicalPath() : ("/data/data/" + pkg);
        if (requireRegularFilePath) {
            try {
                StructStat st = Os.fstat(pfd.getFileDescriptor());
                if (st == null || !OsConstants.S_ISREG(st.st_mode)) {
                    throw new IOException("Refusing non-regular wallpaper file");
                }
            } catch (ErrnoException error) {
                throw new IOException("Cannot inspect wallpaper file", error);
            }
        }
        String linkTarget = null;
        try {
            linkTarget = Os.readlink("/proc/self/fd/" + pfd.getFd());
        } catch (ErrnoException ignored) {}
        if (linkTarget != null && linkTarget.startsWith("/")) {
            String resolved = new File(linkTarget).getCanonicalPath();
            if (isBlockedInternalPath(resolved, dataCanon, pkg)) {
                throw new IOException("Refusing internal sandbox URI");
            }
        } else if (requireRegularFilePath) {
            throw new IOException("Refusing internal sandbox URI");
        }
    }

    private static String sanitizeName(String raw) {
        String name = raw == null ? "wallpaper" : raw;
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) name = name.substring(slash + 1);
        int dot = name.lastIndexOf('.');
        if (dot > 0) name = name.substring(0, dot);
        name = name.replaceAll("[^\\p{L}\\p{N} _-]", "_").trim();
        if (name.isEmpty()) name = "wallpaper";
        return name.substring(0, Math.min(64, name.length()));
    }

    /**
     * Checks EVERY accepted wallpaper in folder (both personal-* and wp-*, regardless of jpg/jpeg casing)
     * so re-importing any existing image or video never creates a duplicate file.
     */
    static File findDuplicateInFolder(File folder, File stage) throws IOException {
        if (folder == null || stage == null || !folder.isDirectory() || !stage.isFile()) return null;
        File[] existing = folder.listFiles();
        if (existing == null || existing.length == 0) return null;
        java.util.Arrays.sort(existing, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        long stageLen = stage.length();
        String stageCanon;
        try { stageCanon = stage.getCanonicalPath(); } catch (IOException ignored) { stageCanon = stage.getAbsolutePath(); }
        for (File candidate : existing) {
            checkCancelled();
            if (candidate == null || candidate.equals(stage) || !accepts(candidate)) continue;
            if (candidate.length() != stageLen) continue;
            String candCanon;
            try { candCanon = candidate.getCanonicalPath(); } catch (IOException ignored) { candCanon = candidate.getAbsolutePath(); }
            if (stageCanon.equals(candCanon)) continue;
            if (WallpaperIntegrity.sameContent(stage, candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private static ImportResult copyStreamToWallpapers(Context context, InputStream source, String safeName) throws IOException {
        File external = context.getExternalFilesDir(null);
        if (external == null) throw new IOException("Wallpaper storage unavailable");
        File folder = new File(external, "wallpapers");
        if (!folder.isDirectory() && !folder.mkdirs() && !folder.isDirectory())
            throw new IOException("Cannot create wallpaper folder");
        File stage = File.createTempFile(".wallpaper-import-", ".tmp", folder);
        File destination = null;
        boolean published = false;
        try {
            if (source == null) throw new IOException("Cannot read wallpaper");
            try (BufferedInputStream input = new BufferedInputStream(source);
                    FileOutputStream output = new FileOutputStream(stage)) {
                // Providers may omit or mislabel MIME/name; enforce limits from the bytes.
                long limit = imageHeader(input) ? IMAGE_LIMIT : VIDEO_LIMIT;
                byte[] buffer = new byte[64 * 1024];
                long total = 0;
                int count;
                while ((count = input.read(buffer)) != -1) {
                    checkCancelled();
                    total += count;
                    if (total > limit) throw new IOException("Wallpaper exceeds size limit");
                    output.write(buffer, 0, count);
                }
                if (total == 0) throw new IOException("Empty wallpaper");
                output.getFD().sync();
            }
            checkCancelled();
            String extension = validatedExtension(stage);
            checkCancelled();
            // Reject duplicate storage across ALL existing wallpapers (wp-*, personal-*, .jpg/.jpeg, etc.).
            File duplicate = findDuplicateInFolder(folder, stage);
            if (duplicate != null) {
                WallpaperIntegrity.deepCheck(context, duplicate);
                published = true;
                return new ImportResult(duplicate, true);
            }
            checkCancelled();
            destination = File.createTempFile("wp-" + safeName + "-", extension, folder);
            // Reserve our own empty name first, so an existing wallpaper is never replaced.
            checkCancelled();
            try { Os.rename(stage.getAbsolutePath(), destination.getAbsolutePath()); }
            catch (ErrnoException error) { throw new IOException("Cannot save wallpaper", error); }
            checkCancelled();
            published = true;
            WallpaperIntegrity.record(context, destination);
            return new ImportResult(destination, false);
        } catch (RuntimeException error) {
            throw new IOException("Invalid or unreadable image/MP4", error);
        } finally {
            if (stage.exists()) stage.delete();
            if (!published && destination != null) destination.delete();
        }
    }

    private static boolean imageHeader(BufferedInputStream input) throws IOException {
        input.mark(16);
        byte[] header = new byte[12];
        int count = 0, read;
        while (count < header.length && (read = input.read(header, count, header.length - count)) > 0) {
            checkCancelled();
            count += read;
        }
        input.reset();
        return count >= 3 && (header[0] & 255) == 255 && (header[1] & 255) == 216 && (header[2] & 255) == 255
            || count >= 8 && (header[0] & 255) == 137 && header[1] == 'P' && header[2] == 'N' && header[3] == 'G'
            || count >= 12 && header[0] == 'R' && header[1] == 'I' && header[2] == 'F' && header[3] == 'F'
                && header[8] == 'W' && header[9] == 'E' && header[10] == 'B' && header[11] == 'P';
    }

    private static String validatedExtension(File file) throws IOException {
        checkCancelled();
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getAbsolutePath(), options);
        if (options.outWidth > 0 && options.outHeight > 0) {
            if (file.length() > IMAGE_LIMIT) throw new IOException("Image exceeds 35 MB");
            if ("image/jpeg".equals(options.outMimeType)) return ".jpg";
            if ("image/png".equals(options.outMimeType)) return ".png";
            if ("image/webp".equals(options.outMimeType)) return ".webp";
            throw new IOException("Unsupported image format");
        }
        checkCancelled();
        MediaMetadataRetriever metadata = new MediaMetadataRetriever();
        try {
            metadata.setDataSource(file.getAbsolutePath());
            String mime = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE);
            String video = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO);
            int width = Integer.parseInt(metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
            int height = Integer.parseInt(metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
            if (mime == null || !mime.toLowerCase(Locale.ROOT).startsWith("video/")
                    || !"yes".equals(video) || width < 1 || height < 1)
                throw new IOException("Not an MP4 video");
            return ".mp4";
        } finally {
            try { metadata.release(); } catch (Exception ignored) {}
        }
    }

    private static String displayName(Context context, Uri uri) {
        String name = uri.getLastPathSegment();
        if ("content".equals(uri.getScheme())) {
            try (Cursor cursor = context.getContentResolver().query(uri,
                    new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (cursor != null && cursor.moveToFirst()) {
                    int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    if (index >= 0 && cursor.getString(index) != null) name = cursor.getString(index);
                }
            } catch (RuntimeException ignored) {}
        }
        if (name == null) name = "wallpaper";
        int dot = name.lastIndexOf('.');
        if (dot > 0) name = name.substring(0, dot);
        name = name.replaceAll("[^\\p{L}\\p{N} _-]", "_").trim();
        if (name.isEmpty()) name = "wallpaper";
        return name.substring(0, Math.min(64, name.length()));
    }

    private static void checkCancelled() throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new IOException("Wallpaper import cancelled");
    }
}
