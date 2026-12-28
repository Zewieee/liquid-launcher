package local.launcherfix;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;
import android.util.AtomicFile;
import com.gathin.tvhome.MainActivity;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/**
 * Full configuration Backup & Restore (SharedPreferences allowlist + app_folders.json + order.txt).
 * Strictly strips tokens, cookies, and ADB keys on both export and restore.
 */
final class LauncherBackupManager {
    private static final String FOLDERS_FILE = "app_folders.json";
    private static final String ORDER_FILE = "order.txt";

    static final class ParsedBackup {
        final Map<String, Map<String, Object>> prefs;
        final String foldersJson;
        final String orderText;
        final int storeCount;
        final int keyCount;

        ParsedBackup(Map<String, Map<String, Object>> prefs, String foldersJson, String orderText,
                     int storeCount, int keyCount) {
            this.prefs = prefs;
            this.foldersJson = foldersJson;
            this.orderText = orderText;
            this.storeCount = storeCount;
            this.keyCount = keyCount;
        }
    }

    static final class SaveResult {
        final File file;
        final int bytes;
        final int storeCount;

        SaveResult(File file, int bytes, int storeCount) {
            this.file = file;
            this.bytes = bytes;
            this.storeCount = storeCount;
        }
    }

    static final class RestoreResult {
        final int storeCount;
        final int keyCount;
        final boolean restoredFolders;
        final boolean restoredOrder;

        RestoreResult(int storeCount, int keyCount, boolean restoredFolders, boolean restoredOrder) {
            this.storeCount = storeCount;
            this.keyCount = keyCount;
            this.restoredFolders = restoredFolders;
            this.restoredOrder = restoredOrder;
        }
    }

    private LauncherBackupManager() {}

    static String exportJson(Context context) throws IOException {
        Context app = context.getApplicationContext();
        if (app == null) app = context;
        Map<String, Map<String, Object>> stores = new LinkedHashMap<>();
        for (String name : LauncherBackupPolicy.ALLOWED_STORES) {
            SharedPreferences sp = app.getSharedPreferences(name, Context.MODE_PRIVATE);
            Map<String, ?> all = sp.getAll();
            if (all != null && !all.isEmpty()) {
                Map<String, Object> copy = new LinkedHashMap<>();
                for (Map.Entry<String, ?> e : all.entrySet()) {
                    if (LauncherBackupPolicy.isAllowedPrefKey(e.getKey()) && e.getValue() != null) {
                        copy.put(e.getKey(), e.getValue());
                    }
                }
                if (!copy.isEmpty()) stores.put(name, copy);
            }
        }
        String foldersJson = readOptionalUtf8(new File(app.getFilesDir(), FOLDERS_FILE), 262_144);
        String orderText = readOptionalUtf8(new File(app.getFilesDir(), ORDER_FILE), LauncherBackupPolicy.MAX_ORDER_BYTES);
        if (orderText != null && !LauncherBackupPolicy.isValidOrderText(orderText)) {
            orderText = null;
        }
        String appVersion = "3.3-liquid-sdf-fix.156";
        try {
            String vn = app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionName;
            if (vn != null && !vn.isEmpty()) appVersion = vn;
        } catch (Throwable ignored) {}
        return encodePayload(stores, foldersJson, orderText, appVersion, System.currentTimeMillis());
    }

    static String encodePayload(Map<String, Map<String, Object>> stores, String foldersJson,
                                String orderText, String appVersion, long exportedAtMs) throws IOException {
        try {
            JSONObject root = new JSONObject();
            root.put("schema", LauncherBackupPolicy.SCHEMA);
            root.put("version", LauncherBackupPolicy.VERSION);
            root.put("appVersion", appVersion == null ? "" : appVersion);
            root.put("exportedAt", exportedAtMs);

            JSONObject prefsObj = new JSONObject();
            if (stores != null) {
                for (Map.Entry<String, Map<String, Object>> storeEntry : stores.entrySet()) {
                    String storeName = storeEntry.getKey();
                    if (!LauncherBackupPolicy.isAllowedPrefStore(storeName)) continue;
                    Map<String, Object> entries = storeEntry.getValue();
                    if (entries == null || entries.isEmpty()) continue;
                    JSONObject storeJson = new JSONObject();
                    for (Map.Entry<String, Object> item : entries.entrySet()) {
                        String k = item.getKey();
                        Object v = item.getValue();
                        if (!LauncherBackupPolicy.isAllowedPrefKey(k) || v == null) continue;
                        JSONObject typed = encodeTypedValue(v);
                        if (typed != null) storeJson.put(k, typed);
                    }
                    if (storeJson.length() > 0) prefsObj.put(storeName, storeJson);
                }
            }
            root.put("prefs", prefsObj);
            if (foldersJson != null && !foldersJson.trim().isEmpty()) {
                root.put("folders", new JSONObject(foldersJson));
            }
            if (orderText != null && LauncherBackupPolicy.isValidOrderText(orderText)) {
                root.put("order", orderText);
            }
            String json = root.toString(2);
            if (json.getBytes(StandardCharsets.UTF_8).length > LauncherBackupPolicy.MAX_BACKUP_BYTES) {
                throw new IOException("Backup exceeds 1 MiB limit");
            }
            return json;
        } catch (JSONException e) {
            throw new IOException("Failed to encode backup JSON", e);
        }
    }

    static ParsedBackup parsePayload(String json) throws IOException {
        if (json == null || json.isEmpty()) throw new IOException("Empty backup");
        byte[] raw = json.getBytes(StandardCharsets.UTF_8);
        if (raw.length > LauncherBackupPolicy.MAX_BACKUP_BYTES) {
            throw new IOException("Backup exceeds 1 MiB limit");
        }
        try {
            JSONTokener tok = new JSONTokener(json);
            Object val = tok.nextValue();
            if (!(val instanceof JSONObject)) throw new IOException("Backup root must be JSON object");
            JSONObject root = (JSONObject) val;
            if (!LauncherBackupPolicy.SCHEMA.equals(root.optString("schema", ""))) {
                throw new IOException("Unsupported backup schema");
            }
            int ver = root.optInt("version", -1);
            if (ver != LauncherBackupPolicy.VERSION) {
                throw new IOException("Unsupported backup version: " + ver);
            }
            Map<String, Map<String, Object>> parsedPrefs = new LinkedHashMap<>();
            int keyCount = 0;
            JSONObject prefsObj = root.optJSONObject("prefs");
            if (prefsObj != null) {
                Iterator<String> storeKeys = prefsObj.keys();
                while (storeKeys.hasNext()) {
                    String storeName = storeKeys.next();
                    if (!LauncherBackupPolicy.isAllowedPrefStore(storeName)) continue;
                    JSONObject storeJson = prefsObj.optJSONObject(storeName);
                    if (storeJson == null) continue;
                    Map<String, Object> map = new LinkedHashMap<>();
                    Iterator<String> itemKeys = storeJson.keys();
                    while (itemKeys.hasNext()) {
                        String k = itemKeys.next();
                        if (!LauncherBackupPolicy.isAllowedPrefKey(k)) continue;
                        JSONObject typed = storeJson.optJSONObject(k);
                        Object decoded = decodeTypedValue(typed);
                        if (decoded != null) {
                            map.put(k, decoded);
                            keyCount++;
                        }
                    }
                    if (!map.isEmpty()) parsedPrefs.put(storeName, map);
                }
            }
            String foldersJson = null;
            JSONObject foldersObj = root.optJSONObject("folders");
            if (foldersObj != null && foldersObj.optInt("version", -1) == 1 && foldersObj.optJSONArray("folders") != null) {
                foldersJson = foldersObj.toString();
            }
            String orderText = root.has("order") && !root.isNull("order") ? root.optString("order", null) : null;
            if (orderText != null && !LauncherBackupPolicy.isValidOrderText(orderText)) {
                orderText = null;
            }
            return new ParsedBackup(parsedPrefs, foldersJson, orderText, parsedPrefs.size(), keyCount);
        } catch (JSONException e) {
            throw new IOException("Malformed backup JSON", e);
        }
    }

    static RestoreResult restoreJson(Context context, String json) throws IOException {
        Context app = context.getApplicationContext();
        if (app == null) app = context;
        ParsedBackup backup = parsePayload(json);

        for (Map.Entry<String, Map<String, Object>> storeEntry : backup.prefs.entrySet()) {
            String storeName = storeEntry.getKey();
            Map<String, Object> items = storeEntry.getValue();
            SharedPreferences sp = app.getSharedPreferences(storeName, Context.MODE_PRIVATE);
            SharedPreferences.Editor ed = sp.edit();
            for (Map.Entry<String, Object> item : items.entrySet()) {
                String k = item.getKey();
                Object v = item.getValue();
                if ("live_wallpaper".equals(storeName) && ("path".equals(k) || "image_fallback".equals(k))) {
                    if (!(v instanceof String) || !isSafeExternalPathString((String) v, app.getPackageName())) {
                        continue;
                    }
                }
                if ("launcher_settings".equals(storeName) && "wallpaper_choice".equals(k) && v instanceof String) {
                    String wc = (String) v;
                    if ((wc.indexOf('/') >= 0 || wc.indexOf('\\') >= 0)
                            && !isSafeExternalPathString(wc, app.getPackageName())) {
                        continue;
                    }
                }
                // Safety guards for device-local file paths when restoring to another TV
                if ("live_wallpaper".equals(storeName) && "enabled".equals(k) && Boolean.TRUE.equals(v)) {
                    Object pathVal = items.get("path");
                    if (!(pathVal instanceof String)
                            || !isSafeExternalPathString((String) pathVal, app.getPackageName())
                            || !new File((String) pathVal).isFile()) {
                        ed.putBoolean(k, false);
                        continue;
                    }
                }
                if ("launcher_font".equals(storeName) && "family".equals(k) && "custom".equals(v)) {
                    if (!FontImport.hasSaved(app)) {
                        ed.putString(k, "default");
                        continue;
                    }
                }
                if ("launcher_font".equals(storeName) && "custom_file".equals(k)) {
                    // Never overwrite private font filename pointer unless that exact file exists locally
                    continue;
                }
                // A key whose stored type differs (tampered backup or schema change) would make
                // every later typed read throw ClassCastException: keep the local value instead.
                Object current = sp.getAll().get(k);
                if (current != null && !sameType(current, v)) {
                    android.util.Log.w("LauncherBackup", "Skipping " + storeName + "/" + k + ": type changed");
                    continue;
                }
                putTyped(ed, k, v);
            }
            if ("launcher_settings".equals(storeName)) {
                long rev = sp.getLong("settings_revision", 0L) + 1L;
                ed.putLong("settings_revision", rev);
            }
            ed.commit();
        }

        boolean restoredFolders = false;
        if (backup.foldersJson != null) {
            byte[] folderBytes = backup.foldersJson.getBytes(StandardCharsets.UTF_8);
            if (folderBytes.length <= 262_144) {
                File f = new File(app.getFilesDir(), FOLDERS_FILE);
                byte[] prev = f.isFile() ? readAllBytes(f, 262_144) : null;
                writeAtomic(f, folderBytes);
                FolderStore.invalidateCache();
                try {
                    FolderStore.read(app);
                    restoredFolders = true;
                } catch (IOException invalid) {
                    if (prev != null) writeAtomic(f, prev);
                    else f.delete();
                    FolderStore.invalidateCache();
                }
            }
        }

        boolean restoredOrder = false;
        if (backup.orderText != null) {
            writeAtomic(new File(app.getFilesDir(), ORDER_FILE), backup.orderText.getBytes(StandardCharsets.UTF_8));
            restoredOrder = true;
        }
        return new RestoreResult(backup.storeCount, backup.keyCount, restoredFolders, restoredOrder);
    }

    static SaveResult saveToStorage(Context context) throws IOException {
        Context app = context.getApplicationContext();
        if (app == null) app = context;
        String json = exportJson(app);
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ParsedBackup meta = parsePayload(json);

        File target = resolveWritableBackupFile(app);
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory()) parent.mkdirs();
        writeAtomic(target, bytes);
        return new SaveResult(target, bytes.length, meta.storeCount);
    }

    static RestoreResult restoreFromStorage(Context context) throws IOException {
        Context app = context.getApplicationContext();
        if (app == null) app = context;
        File found = findNewestBackupFile(app);
        if (found == null || !found.isFile()) {
            throw new IOException("No backup file found");
        }
        String json = readOptionalUtf8(found, LauncherBackupPolicy.MAX_BACKUP_BYTES);
        if (json == null) throw new IOException("Could not read backup file");
        return restoreJson(app, json);
    }

    static File findNewestBackupFile(Context context) {
        File best = null;
        for (File candidate : candidateBackupFiles(context)) {
            if (candidate != null && candidate.isFile() && candidate.length() > 2) {
                if (best == null || candidate.lastModified() > best.lastModified()) {
                    best = candidate;
                }
            }
        }
        return best;
    }

    static boolean isSafeExternalPathString(String rawPath, String ownPkg) {
        if (rawPath == null || rawPath.isEmpty()) return false;
        if (rawPath.indexOf('\0') >= 0 || rawPath.contains("..")) return false;
        String norm = rawPath.replace('\\', '/');
        String pkg = (ownPkg == null || ownPkg.isEmpty()) ? "com.gathin.tvhome.liquid" : ownPkg;
        if (norm.startsWith("/data/data/") || norm.startsWith("/data/user/")
                || norm.startsWith("/data/user_de/") || norm.contains("/data/data/" + pkg)
                || norm.contains("/data/user/0/" + pkg)) {
            return false;
        }
        return true;
    }

    private static File[] candidateBackupFiles(Context context) {
        File ext = null;
        try {
            File extDir = context.getExternalFilesDir(null);
            if (extDir != null) ext = new File(extDir, LauncherBackupPolicy.BACKUP_FILENAME);
        } catch (Throwable ignored) {}
        File dl = null;
        try {
            File pub = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            if (pub != null) dl = new File(pub, LauncherBackupPolicy.BACKUP_FILENAME);
        } catch (Throwable ignored) {}
        return new File[]{ext, dl};
    }

    private static File resolveWritableBackupFile(Context context) throws IOException {
        File[] candidates = candidateBackupFiles(context);
        for (File f : candidates) {
            if (f == null) continue;
            try {
                File dir = f.getParentFile();
                if (dir != null && (dir.isDirectory() || dir.mkdirs()) && dir.canWrite()) {
                    return f;
                }
            } catch (Throwable ignored) {}
        }
        throw new IOException("No writable backup storage available");
    }

    static void applyAfterRestoreOnUi(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        try {
            WallpaperCollectionHelper.invalidateCache();
            LiveWallpaper.refresh(activity);
            if (activity instanceof MainActivity) {
                ((MainActivity) activity).recreate();
            }
        } catch (Throwable ignored) {}
    }

    private static JSONObject encodeTypedValue(Object v) throws JSONException {
        JSONObject out = new JSONObject();
        if (v instanceof Boolean) {
            out.put("t", "b"); out.put("v", v);
        } else if (v instanceof Integer) {
            out.put("t", "i"); out.put("v", v);
        } else if (v instanceof Long) {
            out.put("t", "l"); out.put("v", v);
        } else if (v instanceof Float) {
            float f = (Float) v;
            if (Float.isNaN(f) || Float.isInfinite(f)) return null;
            out.put("t", "f"); out.put("v", (double) f);
        } else if (v instanceof String) {
            out.put("t", "s"); out.put("v", v);
        } else if (v instanceof Set) {
            JSONArray arr = new JSONArray();
            for (Object item : (Set<?>) v) {
                if (item instanceof String) arr.put(item);
            }
            out.put("t", "ss"); out.put("v", arr);
        } else {
            return null;
        }
        return out;
    }

    private static Object decodeTypedValue(JSONObject obj) {
        if (obj == null || !obj.has("t") || !obj.has("v") || obj.isNull("v")) return null;
        String t = obj.optString("t", "");
        try {
            if ("b".equals(t)) return obj.getBoolean("v");
            if ("i".equals(t)) return obj.getInt("v");
            if ("l".equals(t)) return obj.getLong("v");
            if ("f".equals(t)) {
                double d = obj.getDouble("v");
                if (Double.isNaN(d) || Double.isInfinite(d)) return null;
                return (float) d;
            }
            if ("s".equals(t)) {
                Object val = obj.get("v");
                return val instanceof String ? val : null;
            }
            if ("ss".equals(t)) {
                JSONArray arr = obj.getJSONArray("v");
                Set<String> set = new LinkedHashSet<>();
                for (int i = 0; i < arr.length(); i++) {
                    Object item = arr.get(i);
                    if (item instanceof String) set.add((String) item);
                }
                return set;
            }
        } catch (JSONException ignored) {}
        return null;
    }

    static boolean sameType(Object current, Object incoming) {
        if (current == null || incoming == null) return true;
        if (current instanceof java.util.Set) return incoming instanceof java.util.Set;
        return current.getClass() == incoming.getClass();
    }

    @SuppressWarnings("unchecked")
    private static void putTyped(SharedPreferences.Editor ed, String k, Object v) {
        if (v instanceof Boolean) ed.putBoolean(k, (Boolean) v);
        else if (v instanceof Integer) ed.putInt(k, (Integer) v);
        else if (v instanceof Long) ed.putLong(k, (Long) v);
        else if (v instanceof Float) ed.putFloat(k, (Float) v);
        else if (v instanceof String) ed.putString(k, (String) v);
        else if (v instanceof Set) ed.putStringSet(k, (Set<String>) v);
    }

    private static String readOptionalUtf8(File file, int maxBytes) {
        if (file == null || !file.isFile() || file.length() <= 0 || file.length() > maxBytes) return null;
        try {
            byte[] bytes = readAllBytes(file, maxBytes);
            return bytes == null ? null : new String(bytes, StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            return null;
        }
    }

    static byte[] readAllBytes(File file, int maxBytes) throws IOException {
        long len = file.length();
        if (len < 0 || len > maxBytes) throw new IOException("File too large");
        byte[] out = new byte[(int) len];
        try (FileInputStream in = new FileInputStream(file)) {
            int off = 0;
            while (off < out.length) {
                int n = in.read(out, off, out.length - off);
                if (n < 0) throw new IOException("Truncated file: " + file.getName());
                off += n;
            }
        }
        return out;
    }

    private static void writeAtomic(File target, byte[] bytes) throws IOException {
        AtomicFile atomic = new AtomicFile(target);
        FileOutputStream fos = null;
        try {
            fos = atomic.startWrite();
            fos.write(bytes);
            fos.getFD().sync();
            atomic.finishWrite(fos);
        } catch (IOException | RuntimeException e) {
            if (fos != null) atomic.failWrite(fos);
            throw new IOException("Atomic write failed: " + target.getName(), e);
        }
    }
}
