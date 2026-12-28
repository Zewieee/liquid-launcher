package local.launcherfix;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import com.gathin.tvhome.Backdrop;
import com.gathin.tvhome.ClearGlass;
import com.gathin.tvhome.SettingsPopup;
import java.io.File;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Borderless Liquid Glass TV hub for Wi-Fi QR phone transfers (wallpapers, MP4 videos, TTF/OTF fonts)
 * and one-click JSON Backup & Restore. Ephemeral LAN server runs strictly while this dialog is visible.
 */
public final class LanTransferDialog {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static WeakReference<Session> active = new WeakReference<>(null);

    private LanTransferDialog() {}

    /** Renders a high-contrast QR matrix with 4-module white quiet zone onto any Canvas. */
    static void drawQrOnCanvas(Canvas canvas, boolean[][] matrix, int w, int h) {
        if (canvas == null || matrix == null || matrix.length == 0 || w <= 0 || h <= 0) return;
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(0xffffffff);
        canvas.drawRect(0f, 0f, w, h, paint);

        int n = matrix.length;
        int quiet = 4;
        int total = n + quiet * 2;
        float side = Math.min(w, h);
        float cell = side / total;
        float offsetX = (w - cell * total) * 0.5f;
        float offsetY = (h - cell * total) * 0.5f;

        paint.setAntiAlias(false);
        paint.setColor(0xff0d1118);
        for (int r = 0; r < n; r++) {
            float top = offsetY + (r + quiet) * cell;
            float bottom = offsetY + (r + quiet + 1) * cell;
            for (int c = 0; c < n; c++) {
                if (!matrix[r][c]) continue;
                float left = offsetX + (c + quiet) * cell;
                float right = offsetX + (c + quiet + 1) * cell;
                canvas.drawRect(left, top, right, bottom, paint);
            }
        }
    }

    public static void show(SettingsPopup popup, View anchor) {
        if (popup == null || popup.activity == null || popup.activity.isFinishing() || popup.activity.isDestroyed()) return;
        show(popup.activity, popup.dp, popup.vi, anchor);
    }

    static void show(Activity owner, float dp, boolean vi, View anchor) {
        if (owner == null || owner.isFinishing() || owner.isDestroyed()) return;
        Session prev = active.get();
        if (prev != null && prev.dialog.isShowing()) {
            prev.closeImmediate();
        }
        Session session = new Session(owner, dp, vi, anchor);
        active = new WeakReference<>(session);
        session.open();
    }

    public static boolean dismiss(Activity owner) {
        Session session = active.get();
        if (session == null || (owner != null && session.owner != owner)) return false;
        session.restoreFocus = false;
        session.closeImmediate();
        return true;
    }

    public static boolean dismissFromBack(Activity owner) {
        Session session = active.get();
        if (session == null || session.owner != owner || session.closed || !session.dialog.isShowing()) return false;
        CrystalSoundEngine.playClose(owner);
        PopupOptimizer.dismissAnimated(session.dialog, true);
        return true;
    }

    private static final class QrView extends View {
        private boolean[][] matrix;
        QrView(Context context) {
            super(context);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
        void setMatrix(boolean[][] next) {
            matrix = next;
            invalidate();
        }
        @Override
        protected void onDraw(Canvas canvas) {
            drawQrOnCanvas(canvas, matrix, getWidth(), getHeight());
        }
    }

    private static final class Session {
        final Activity owner;
        final Context app;
        final float dp;
        final boolean vi;
        final WeakReference<View> anchorRef;
        final Dialog dialog;
        final QrView qrView;
        final TextView urlView, statusView, backupBtn, restoreBtn, closeBtn;
        final File tempDir;

        LanCompanionServer server;
        volatile boolean closed;
        boolean busyStorage;
        boolean restoreFocus = true;

        Session(Activity owner, float dp, boolean vi, View anchor) {
            this.owner = owner;
            this.app = owner.getApplicationContext() != null ? owner.getApplicationContext() : owner;
            this.dp = dp;
            this.vi = vi;
            this.anchorRef = new WeakReference<>(anchor);
            this.tempDir = new File(app.getCacheDir(), "lan-transfer");

            dialog = new Dialog(owner) {
                @Override
                public void onBackPressed() {
                    PopupOptimizer.dismissAnimated(this, true);
                }
                @Override
                protected void onStop() {
                    stopServer();
                    super.onStop();
                }
            };
            dialog.setOwnerActivity(owner);
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

            DisplayMetrics dm = owner.getResources().getDisplayMetrics();
            int panelW = Math.min(px(680), Math.max(px(520), dm.widthPixels - px(64)));

            LinearLayout root = new LinearLayout(owner);
            root.setTag("lan_transfer_dialog");
            root.setOrientation(LinearLayout.HORIZONTAL);
            root.setGravity(Gravity.CENTER_VERTICAL);
            root.setPadding(px(22), px(20), px(22), px(20));
            root.setBackground(ClearGlass.panel(px(24), dp));
            root.setLayoutParams(new android.widget.FrameLayout.LayoutParams(panelW, -2, Gravity.CENTER));

            // Left: Crisp white-framed QR card + LAN URL
            LinearLayout left = new LinearLayout(owner);
            left.setOrientation(LinearLayout.VERTICAL);
            left.setGravity(Gravity.CENTER_HORIZONTAL);
            qrView = new QrView(owner);
            GradientDrawable qrFrame = new GradientDrawable();
            qrFrame.setColor(Color.WHITE);
            qrFrame.setCornerRadius(px(16));
            qrView.setBackground(qrFrame);
            qrView.setClipToOutline(true);
            left.addView(qrView, new LinearLayout.LayoutParams(px(210), px(210)));

            urlView = label(vi ? "Đang mở Wi-Fi…" : "Starting Wi-Fi…", 10.5f, 0xd8ffffff, true);
            urlView.setTypeface(Typeface.MONOSPACE);
            urlView.setGravity(Gravity.CENTER);
            urlView.setSingleLine(false);
            urlView.setMaxLines(2);
            LinearLayout.LayoutParams urlLp = new LinearLayout.LayoutParams(px(228), -2);
            urlLp.topMargin = px(10);
            left.addView(urlView, urlLp);
            root.addView(left, new LinearLayout.LayoutParams(px(236), -2));

            // Right: Title, guidance, Backup/Restore buttons, live status
            LinearLayout right = new LinearLayout(owner);
            right.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(0, -2, 1f);
            rightLp.setMarginStart(px(22));
            root.addView(right, rightLp);

            TextView heading = label(vi ? "Chuyển tệp & Sao lưu" : "Transfer & Backup", 18f, Color.WHITE, true);
            right.addView(heading, new LinearLayout.LayoutParams(-1, -2));

            TextView desc = label(vi
                ? "Quét QR bằng điện thoại cùng Wi-Fi để gửi ảnh nền, video MP4, phông TTF/OTF hoặc tải/nạp sao lưu."
                : "Scan QR on a phone on the same Wi-Fi to upload wallpapers, MP4 videos, TTF/OTF fonts, or backups.",
                11.5f, 0xc4ffffff, false);
            desc.setSingleLine(false);
            desc.setMaxLines(3);
            LinearLayout.LayoutParams descLp = new LinearLayout.LayoutParams(-1, -2);
            descLp.topMargin = px(6);
            right.addView(desc, descLp);

            backupBtn = actionBtn(vi ? "Sao lưu cấu hình vào máy" : "Save backup to TV storage",
                "lan_backup_save", this::runSaveBackup);
            LinearLayout.LayoutParams b1Lp = new LinearLayout.LayoutParams(-1, px(42));
            b1Lp.topMargin = px(14);
            right.addView(backupBtn, b1Lp);

            restoreBtn = actionBtn(vi ? "Khôi phục từ tệp sao lưu" : "Restore backup from TV storage",
                "lan_backup_restore", this::runRestoreBackup);
            LinearLayout.LayoutParams b2Lp = new LinearLayout.LayoutParams(-1, px(42));
            b2Lp.topMargin = px(8);
            right.addView(restoreBtn, b2Lp);

            closeBtn = actionBtn(vi ? "Đóng & tắt cổng Wi-Fi" : "Close & stop Wi-Fi server",
                "lan_transfer_close", () -> PopupOptimizer.dismissAnimated(dialog, true));
            LinearLayout.LayoutParams b3Lp = new LinearLayout.LayoutParams(-1, px(38));
            b3Lp.topMargin = px(8);
            right.addView(closeBtn, b3Lp);

            statusView = label(vi ? "Sẵn sàng nhận tệp từ điện thoại" : "Ready for phone uploads", 10.5f, 0xb8d8f0ff, false);
            statusView.setSingleLine(false);
            statusView.setMaxLines(2);
            LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(-1, -2);
            stLp.topMargin = px(10);
            right.addView(statusView, stLp);

            wireFocus();
            FontChoice.apply(root);
            Backdrop.wrap(owner, dialog, root, true, 0);
            dialog.setOnDismissListener(d -> dispose());
            CrystalSoundEngine.attachDialog(owner, dialog);
        }

        private void wireFocus() {
            backupBtn.setNextFocusUpId(backupBtn.getId());
            backupBtn.setNextFocusDownId(restoreBtn.getId());
            restoreBtn.setNextFocusUpId(backupBtn.getId());
            restoreBtn.setNextFocusDownId(closeBtn.getId());
            closeBtn.setNextFocusUpId(restoreBtn.getId());
            closeBtn.setNextFocusDownId(closeBtn.getId());
            for (View v : new View[]{backupBtn, restoreBtn, closeBtn}) {
                v.setNextFocusLeftId(v.getId());
                v.setNextFocusRightId(v.getId());
            }
        }

        void open() {
            startServer();
            dialog.show();
            Window w = dialog.getWindow();
            if (w != null) w.setLayout(-1, -1);
            backupBtn.requestFocus();
        }

        private void startServer() {
            String ip = LanCompanionServer.resolveLanIpv4();
            if (ip == null) {
                urlView.setText(vi ? "Chưa có Wi-Fi / LAN" : "No Wi-Fi / LAN IP");
                setStatus(vi ? "Hãy nối Wi-Fi để quét QR (vẫn sao lưu cục bộ được)"
                    : "Connect Wi-Fi for QR transfer (local backup still works)");
                return;
            }
            try {
                LanCompanionServer srv = new LanCompanionServer(tempDir, vi, Build.MODEL,
                    new LanCompanionServer.HandlerCallbacks() {
                        @Override
                        public String exportBackupJson() throws IOException {
                            setStatusAsync(vi ? "Điện thoại đang tải tệp sao lưu…" : "Phone downloaded backup JSON");
                            return LauncherBackupManager.exportJson(app);
                        }

                        @Override
                        public String handleUpload(String kind, String fileName, File tempFile) throws IOException {
                            return processPhoneUpload(kind, fileName, tempFile);
                        }
                    });
                srv.start(java.net.InetAddress.getByName(ip));
                server = srv;
                String url = "http://" + ip + ":" + srv.port() + "/" + srv.token() + "/";
                qrView.setMatrix(QrMatrixEncoder.encode(url));
                urlView.setText(url);
            } catch (IOException | RuntimeException e) {
                urlView.setText(vi ? "Không mở được cổng LAN" : "Could not open LAN port");
                setStatus(e.getMessage() == null ? "LAN unavailable" : e.getMessage());
            }
        }

        private String processPhoneUpload(String kind, String fileName, File tempFile) throws IOException {
            if ("wallpaper".equals(kind)) {
                setStatusAsync((vi ? "Đang xử lý hình nền: " : "Importing wallpaper: ") + fileName);
                WallpaperMedia.ImportResult res = WallpaperMedia.copyStagedWithResult(app, tempFile, fileName);
                WallpaperMedia.publishImported(app, res.file);
                MAIN.post(() -> {
                    if (!owner.isFinishing() && !owner.isDestroyed()) {
                        LiveWallpaper.refresh(owner);
                    }
                    setStatus(res.duplicate
                        ? ((vi ? "✓ Ảnh đã có trong bộ sưu tập: " : "✓ Already in collection: ") + fileName)
                        : ((vi ? "✓ Đã áp dụng hình nền: " : "✓ Applied wallpaper: ") + fileName));
                });
                return res.duplicate
                    ? ((vi ? "Ảnh đã có trong bộ sưu tập " : "Already in collection ") + fileName)
                    : ((vi ? "Đã áp dụng hình nền " : "Applied wallpaper ") + fileName);
            }
            if ("font".equals(kind)) {
                setStatusAsync((vi ? "Đang nhập phông chữ: " : "Importing font: ") + fileName);
                String label = FontImport.importFromFile(app, tempFile, fileName);
                setStatusAsync((vi ? "✓ Đã áp dụng phông: " : "✓ Applied font: ") + label);
                return (vi ? "Đã áp dụng phông " : "Applied font ") + label;
            }
            if ("backup".equals(kind)) {
                if (closed) throw new IOException("Transfer closed");
                byte[] data = LauncherBackupManager.readAllBytes(tempFile, (int) LauncherBackupPolicy.MAX_BACKUP_BYTES);
                // The user may have closed the dialog while the body was uploading.
                if (closed) throw new IOException("Transfer closed");
                String json = new String(data, StandardCharsets.UTF_8);
                LauncherBackupManager.RestoreResult res = LauncherBackupManager.restoreJson(app, json);
                String summary = formatRestoreSummary(res);
                MAIN.post(() -> {
                    if (owner.isFinishing() || owner.isDestroyed()) return;
                    if (!closed) {
                        setStatus("✓ " + summary);
                        PopupOptimizer.dismissImmediate(dialog, false);
                    }
                    Toast.makeText(owner, summary, Toast.LENGTH_SHORT).show();
                    LauncherBackupManager.applyAfterRestoreOnUi(owner);
                });
                return summary;
            }
            throw new IOException("Unsupported upload kind");
        }

        private void runSaveBackup() {
            if (closed || busyStorage) return;
            busyStorage = true;
            setStatus(vi ? "Đang sao lưu cấu hình…" : "Saving backup…");
            new Thread(() -> {
                try {
                    LauncherBackupManager.SaveResult res = LauncherBackupManager.saveToStorage(app);
                    String kb = String.format(Locale.US, "%.1f KB", res.bytes / 1024.0);
                    String pathHint = res.file.getParentFile() != null
                        ? (res.file.getParentFile().getName() + "/" + res.file.getName())
                        : res.file.getName();
                    String msg = vi
                        ? ("✓ Đã lưu " + pathHint + " (" + kb + " · " + res.storeCount + " nhóm)")
                        : ("✓ Saved " + pathHint + " (" + kb + " · " + res.storeCount + " groups)");
                    MAIN.post(() -> {
                        busyStorage = false;
                        if (!closed) {
                            setStatus(msg);
                            Toast.makeText(owner, msg, Toast.LENGTH_SHORT).show();
                        }
                    });
                } catch (IOException | RuntimeException e) {
                    String err = (vi ? "Sao lưu thất bại: " : "Backup failed: ")
                        + (e.getMessage() == null ? "IO" : e.getMessage());
                    MAIN.post(() -> {
                        busyStorage = false;
                        if (!closed) setStatus(err);
                    });
                }
            }, "liquid-backup-save").start();
        }

        private void runRestoreBackup() {
            if (closed || busyStorage) return;
            busyStorage = true;
            setStatus(vi ? "Đang tìm tệp sao lưu…" : "Loading backup file…");
            new Thread(() -> {
                try {
                    LauncherBackupManager.RestoreResult res = LauncherBackupManager.restoreFromStorage(app);
                    String summary = formatRestoreSummary(res);
                    MAIN.post(() -> {
                        busyStorage = false;
                        if (!closed) {
                            Toast.makeText(owner, summary, Toast.LENGTH_SHORT).show();
                            PopupOptimizer.dismissImmediate(dialog, false);
                            LauncherBackupManager.applyAfterRestoreOnUi(owner);
                        }
                    });
                } catch (IOException | RuntimeException e) {
                    String err = vi
                        ? "Chưa tìm thấy LiquidLauncher-backup.json (hoặc hãy gửi từ điện thoại)"
                        : "No LiquidLauncher-backup.json found (or upload from phone)";
                    MAIN.post(() -> {
                        busyStorage = false;
                        if (!closed) setStatus(err);
                    });
                }
            }, "liquid-backup-restore").start();
        }

        private String formatRestoreSummary(LauncherBackupManager.RestoreResult res) {
            return vi
                ? ("Đã khôi phục " + res.storeCount + " nhóm cài đặt"
                    + (res.restoredFolders ? " · thư mục" : "")
                    + (res.restoredOrder ? " · thứ tự app" : ""))
                : ("Restored " + res.storeCount + " settings groups"
                    + (res.restoredFolders ? " · folders" : "")
                    + (res.restoredOrder ? " · app order" : ""));
        }

        private void setStatusAsync(String msg) {
            MAIN.post(() -> { if (!closed) setStatus(msg); });
        }

        private void setStatus(String msg) {
            if (statusView != null && msg != null) statusView.setText(msg);
        }

        private void stopServer() {
            LanCompanionServer srv = server;
            server = null;
            if (srv != null) srv.close();
            if (tempDir != null && tempDir.isDirectory()) {
                File[] stale = tempDir.listFiles();
                if (stale != null) {
                    for (File f : stale) {
                        if (f != null && f.isFile() && f.getName().endsWith(".tmp")) f.delete();
                    }
                }
            }
        }

        void closeImmediate() {
            stopServer();
            PopupOptimizer.dismissImmediate(dialog, false);
            dispose();
        }

        void dispose() {
            if (closed) return;
            closed = true;
            stopServer();
            if (active.get() == this) active = new WeakReference<>(null);
            View anchor = anchorRef.get();
            if (restoreFocus && !owner.isFinishing() && !owner.isDestroyed()
                    && anchor != null && anchor.isAttachedToWindow()) {
                anchor.requestFocus();
            }
        }

        private int px(float v) { return Math.round(v * dp); }

        private TextView label(String text, float sp, int color, boolean bold) {
            TextView tv = new TextView(owner);
            tv.setText(text);
            tv.setTextSize(sp);
            tv.setTextColor(color);
            if (bold) tv.setTypeface(Typeface.DEFAULT_BOLD);
            tv.setSingleLine(true);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            tv.setIncludeFontPadding(false);
            return tv;
        }

        private TextView actionBtn(String text, String tag, Runnable action) {
            TextView btn = label(text, 12.5f, Color.WHITE, true);
            btn.setId(View.generateViewId());
            btn.setTag(tag);
            btn.setFocusable(true);
            btn.setClickable(true);
            btn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            btn.setPadding(px(14), 0, px(14), 0);
            StateListDrawable bg = new StateListDrawable();
            GradientDrawable focusBg = new GradientDrawable();
            focusBg.setCornerRadius(px(12));
            focusBg.setColor(0xc448627d);
            GradientDrawable idleBg = new GradientDrawable();
            idleBg.setCornerRadius(px(12));
            idleBg.setColor(0x28ffffff);
            bg.addState(new int[]{android.R.attr.state_focused}, focusBg);
            bg.addState(new int[]{android.R.attr.state_pressed}, focusBg);
            bg.addState(new int[]{}, idleBg);
            btn.setBackground(bg);
            btn.setOnClickListener(v -> action.run());
            return btn;
        }
    }
}
