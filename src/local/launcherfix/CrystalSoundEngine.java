package local.launcherfix;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.ActionMode;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.SearchEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.Window;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextClock;
import android.widget.TextView;
import com.gathin.tvhome.Backdrop;
import com.gathin.tvhome.ClearGlass;
import com.gathin.tvhome.MainActivity;
import com.gathin.tvhome.PaperTransition;
import com.gathin.tvhome.SettingsPopup;
import com.gathin.tvhome.WallpaperPopup;
import java.lang.ref.WeakReference;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Popup host, Quick-Select dialogs, Wallpaper Transition setting, and Ambient Screensaver Engine.
 * UI audio synthesis & playback were completely removed in fix.187; legacy audio hook methods
 * remain as zero-cost no-op ABI stubs for smali callers.
 */
public final class CrystalSoundEngine {
    public static final String TAG_SETTING = "sp_crystal_ui_sound";
    public static final String TAG_TRANSITION_SETTING = "sp_wallpaper_transition";
    public static final String TAG_AMBIENT_SETTING = "sp_ambient_mode";
    public static final String TAG_AMBIENT_HUD = "crystal_ambient_hud";
    public static final String TAG_POPUP_SHELL = "crystal_popup_double_bezel";
    public static final String KEY_AMBIENT_TIMEOUT = "ambient_timeout_sec";
    public static final int DEFAULT_AMBIENT_TIMEOUT_SEC = 180;
    public static final int MODE_OFF = 0;

    private CrystalSoundEngine() {}

    // =========================================================================
    // Retired Audio ABI No-Op Stubs (zero allocation, zero threads, zero audio)
    // =========================================================================

    public static int getMode(Context context) { return MODE_OFF; }
    public static void setMode(Context context, int mode) {}
    public static void ensureInit(Context context) {}
    public static void unloadInactivePacks(int keepPack) {}
    public static void trimMemory(int level) {}
    public static void onKeyEvent(Context context, KeyEvent event) {}
    public static void playSelect(Context context) {}
    public static void playOpen(Context context) {}
    public static void playClose(Context context) {}
    public static void playWallpaperApply(Context context) {}
    public static void playPreview(Context context, int mode) {}

    // =========================================================================
    // Dialog Window Callback (Fonts + Smooth Back Dismissal) & Popup Wrapper
    // =========================================================================

    public static void attachDialog(final Context context, final Dialog dialog) {
        attachDialog(context, dialog, true);
    }

    public static void attachDialog(final Context context, final Dialog dialog, boolean applyFonts) {
        if (context == null || dialog == null) return;
        try {
            Window window = dialog.getWindow();
            if (window == null) return;
            if (applyFonts) {
                FontChoice.apply(window.getDecorView());
            }
            Window.Callback existing = window.getCallback();
            if (existing instanceof DialogWindowCallback) return;
            if (existing != null) {
                window.setCallback(new DialogWindowCallback(dialog, existing));
            }
        } catch (Throwable ignored) {}
    }

    /**
     * Keeps spacing around Backdrop-hosted popup panels without a visible outer bezel.
     */
    public static View wrapPopupPanel(Activity activity, View panel) {
        if (activity == null || panel == null || panel.getParent() != null || TAG_POPUP_SHELL.equals(panel.getTag())) {
            return panel;
        }
        float dp = activity.getResources().getDisplayMetrics().density;
        FrameLayout outerShell = new FrameLayout(activity);
        outerShell.setTag(TAG_POPUP_SHELL);
        int shellPad = Math.round(5 * dp);
        outerShell.setPadding(shellPad, shellPad, shellPad, shellPad);
        outerShell.addView(panel, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ));
        return outerShell;
    }

    // =========================================================================
    // Settings Popup Attachments (Wallpaper Transition & Ambient Screensaver)
    // =========================================================================

    private static TextView createSettingRow(Context context, float dp, String tag) {
        TextView row = new TextView(context);
        row.setTag(tag);
        row.setId(View.generateViewId());
        row.setFocusable(true);
        row.setClickable(true);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int padH = Math.round(14 * dp);
        row.setPadding(padH, 0, padH, 0);
        row.setTextSize(13);
        row.setTextColor(0xffffffff);
        row.setSingleLine(true);
        row.setEllipsize(TextUtils.TruncateAt.END);
        return row;
    }

    private static void addSettingRow(LinearLayout parent, float dp, TextView row) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            Math.round(44 * dp)
        );
        lp.topMargin = Math.round(6 * dp);
        parent.addView(row, lp);
    }

    private static LinearLayout resolveMiddleColumn(SettingsPopup popup) {
        if (popup == null) return null;
        View anchor = popup.wallpaperRow != null ? popup.wallpaperRow : popup.advancedRow;
        if (anchor == null) return null;
        ViewParent parent = anchor.getParent();
        return parent instanceof LinearLayout ? (LinearLayout) parent : null;
    }

    /**
     * Attaches Wallpaper Transition and Ambient Screensaver rows inside SettingsPopup.
     */
    public static void attachSetting(final SettingsPopup popup, final LinearLayout rows) {
        if (popup == null || popup.activity == null) return;
        attachTransitionSetting(popup);
        attachAmbientSetting(popup);
    }

    private static void attachTransitionSetting(final SettingsPopup popup) {
        LinearLayout col = resolveMiddleColumn(popup);
        if (col == null || col.findViewWithTag(TAG_TRANSITION_SETTING) != null) return;

        final Context context = popup.activity;
        final TextView transRow = createSettingRow(context, popup.dp, TAG_TRANSITION_SETTING);

        final Runnable updateTransLabel = new Runnable() {
            @Override
            public void run() {
                String key = PaperTransition.chosen(context);
                String state = WallpaperTransitionCrop.label(key, popup.vi);
                String text = popup.vi
                    ? ("Hiệu ứng chuyển ảnh · " + state)
                    : ("Transition · " + state);
                transRow.setText(text);
                transRow.setContentDescription(text);
            }
        };
        updateTransLabel.run();

        transRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showTransitionEffectDialog(popup, transRow, updateTransLabel);
            }
        });

        addSettingRow(col, popup.dp, transRow);
    }

    private static void attachAmbientSetting(final SettingsPopup popup) {
        LinearLayout col = resolveMiddleColumn(popup);
        if (col == null || col.findViewWithTag(TAG_AMBIENT_SETTING) != null) return;

        final Context context = popup.activity;
        final TextView ambientRow = createSettingRow(context, popup.dp, TAG_AMBIENT_SETTING);

        final Runnable updateAmbientLabel = new Runnable() {
            @Override
            public void run() {
                int sec = getAmbientTimeoutSec(context);
                String state = ambientTimeoutLabel(sec, popup.vi);
                String text = popup.vi
                    ? ("Chế độ chờ Ambient · " + state)
                    : ("Ambient mode · " + state);
                ambientRow.setText(text);
                ambientRow.setContentDescription(text);
            }
        };
        updateAmbientLabel.run();

        ambientRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showAmbientModeDialog(popup, ambientRow, updateAmbientLabel);
            }
        });

        addSettingRow(col, popup.dp, ambientRow);
    }

    public static void showAmbientModeDialog(final SettingsPopup popup, final View anchor, final Runnable onUpdated) {
        if (popup == null || popup.activity == null) return;
        final Activity activity = popup.activity;
        final boolean vi = popup.vi;
        final String[] keys = new String[]{
            "preview", "60",
            "180", "300",
            "600", "0"
        };
        String currentKey = String.valueOf(getAmbientTimeoutSec(activity));
        String title = vi ? "Chế độ chờ Ambient & Tự động đổi nền" : "Ambient Screensaver & Auto Wallpaper";

        showQuickSelectDialog(
            activity,
            popup.dp,
            anchor,
            title,
            keys,
            currentKey,
            new Function<String, String>() {
                @Override
                public String apply(String k) {
                    if ("preview".equals(k)) {
                        return vi ? "Xem thử ngay" : "Preview now";
                    }
                    try {
                        int sec = Integer.parseInt(k);
                        return ambientOptionLabel(sec, vi);
                    } catch (NumberFormatException e) {
                        return k;
                    }
                }
            },
            null,
            new Consumer<String>() {
                @Override
                public void accept(String k) {
                    if ("preview".equals(k)) {
                        if (popup.dialog != null && popup.dialog.isShowing()) {
                            PopupOptimizer.dismissImmediate(popup.dialog, false);
                        }
                        Handler ah = ambientHandler();
                        if (sAmbientPreviewRunnable != null && ah != null) {
                            ah.removeCallbacks(sAmbientPreviewRunnable);
                        }
                        final WeakReference<Activity> previewRef = new WeakReference<>(activity);
                        sAmbientPreviewRunnable = new Runnable() {
                            @Override
                            public void run() {
                                if (sAmbientPreviewRunnable == this) {
                                    sAmbientPreviewRunnable = null;
                                }
                                Activity target = previewRef.get();
                                if (canEnterAmbient(target)) {
                                    enterAmbientMode(target);
                                }
                            }
                        };
                        if (ah != null) ah.postDelayed(sAmbientPreviewRunnable, 180L);
                        return;
                    }
                    try {
                        int sec = Integer.parseInt(k);
                        setAmbientTimeoutSec(activity, sec);
                    } catch (NumberFormatException ignored) {}
                    if (onUpdated != null) {
                        onUpdated.run();
                    }
                    scheduleAmbientCheck(activity);
                }
            },
            true
        );
    }

    public static void showTransitionEffectDialog(final SettingsPopup popup, final View anchor, final Runnable onUpdated) {
        if (popup == null || popup.activity == null) return;
        final Context context = popup.activity;
        final boolean vi = popup.vi;
        final String[] keys = WallpaperTransitionCrop.ALL_KEYS;
        String currentKey = PaperTransition.chosen(context);
        String title = vi ? "Chọn hiệu ứng chuyển hình nền" : "Select Wallpaper Transition";

        showQuickSelectDialog(
            popup.activity,
            popup.dp,
            anchor,
            title,
            keys,
            currentKey,
            new Function<String, String>() {
                @Override
                public String apply(String k) {
                    return WallpaperTransitionCrop.label(k, vi);
                }
            },
            null,
            new Consumer<String>() {
                @Override
                public void accept(String k) {
                    context.getSharedPreferences("launcher_settings", Context.MODE_PRIVATE)
                        .edit()
                        .putString("wallpaper_transition", k)
                        .apply();
                    if (onUpdated != null) {
                        onUpdated.run();
                    }
                }
            },
            true
        );
    }

    static void showQuickSelectDialog(
        final Activity activity,
        final float dp,
        final View anchor,
        final String titleText,
        final String[] keys,
        final String currentKey,
        final Function<String, String> labelFn,
        final Consumer<String> onFocusPreview,
        final Consumer<String> onSelect,
        final boolean attachWindowCallback
    ) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;

        final Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        final LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClickable(true);
        card.setClipChildren(false);
        card.setBackground(ClearGlass.panel(Math.round(24 * dp), dp));

        int padH = Math.round(20 * dp);
        int padV = Math.round(18 * dp);
        card.setPadding(padH, padV, padH, padV);

        TextView titleView = new TextView(activity);
        titleView.setText(titleText);
        titleView.setTextSize(16.0f);
        titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        titleView.setLetterSpacing(-0.015f);
        titleView.setTextColor(0xFFFAFBFF);
        titleView.setSingleLine(true);
        ClearGlass.shadow(titleView, dp);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        );
        titleLp.bottomMargin = Math.round(12 * dp);
        card.addView(titleView, titleLp);

        final int count = keys.length;
        final int cols = 2;
        final int rowsCount = (count + cols - 1) / cols;
        final TextView[] cells = new TextView[count];
        final boolean[] focusPreviewReady = new boolean[]{false};
        final boolean[] selectedOnce = new boolean[]{false};
        TextView initialFocus = null;

        int cellW = Math.round(218 * dp);
        int cellH = Math.round(38 * dp);
        int colGap = Math.round(8 * dp);
        int rowGap = Math.round(6 * dp);
        int cellPadH = Math.round(12 * dp);

        for (int r = 0; r < rowsCount; r++) {
            LinearLayout rowLayout = new LinearLayout(activity);
            rowLayout.setOrientation(LinearLayout.HORIZONTAL);
            rowLayout.setClipChildren(false);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            );
            if (r > 0) {
                rowLp.topMargin = rowGap;
            }

            for (int c = 0; c < cols; c++) {
                final int idx = r * cols + c;
                if (idx >= count) break;
                final String key = keys[idx];
                final boolean isSelected = key.equals(currentKey);

                final TextView cell = new TextView(activity);
                String rawLabel = labelFn.apply(key);
                cell.setText(rawLabel);
                cell.setContentDescription(rawLabel);
                cell.setTextSize(13.0f);
                cell.setTypeface(Typeface.create(isSelected ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
                cell.setFontFeatureSettings("tnum");
                cell.setTextColor(isSelected ? 0xFFFFFFFF : 0xE6F4F7FC);
                cell.setSingleLine(true);
                cell.setEllipsize(TextUtils.TruncateAt.END);
                cell.setIncludeFontPadding(false);
                cell.setGravity(Gravity.CENTER_VERTICAL);
                cell.setPadding(cellPadH, 0, cellPadH, 0);
                cell.setCompoundDrawablesRelativeWithIntrinsicBounds(
                    new StatusIndicatorDrawable(dp, isSelected), null, null, null
                );
                cell.setCompoundDrawablePadding(Math.round(9 * dp));
                ClearGlass.shadow(cell, dp);
                cell.setFocusable(true);
                cell.setClickable(true);
                cell.setSelected(isSelected);
                cell.setBackground(new ClearGlass.Plate(Math.round(12 * dp), dp, -1.0f));

                LinearLayout.LayoutParams cellLp = new LinearLayout.LayoutParams(cellW, cellH);
                if (c > 0) {
                    cellLp.leftMargin = colGap;
                }
                rowLayout.addView(cell, cellLp);
                cells[idx] = cell;

                if (isSelected) {
                    initialFocus = cell;
                }

                final boolean[] armed = new boolean[]{false};
                cell.setOnFocusChangeListener(new View.OnFocusChangeListener() {
                    @Override
                    public void onFocusChange(View v, boolean hasFocus) {
                        if (!hasFocus && armed[0]) {
                            armed[0] = false;
                            v.animate().scaleX(1f).scaleY(1f).setDuration(100L).start();
                        }
                        if (hasFocus && focusPreviewReady[0] && onFocusPreview != null) {
                            onFocusPreview.accept(key);
                        }
                    }
                });

                cell.setOnKeyListener(new View.OnKeyListener() {
                    @Override
                    public boolean onKey(View v, int keyCode, KeyEvent event) {
                        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE) {
                            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
                                PopupOptimizer.dismissAnimated(dialog, true);
                            }
                            return true;
                        }
                        if (isConfirmKey(keyCode)) {
                            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                                armed[0] = true;
                                v.animate().scaleX(0.98f).scaleY(0.98f).setDuration(100L).start();
                            } else if (event.getAction() == KeyEvent.ACTION_UP) {
                                boolean wasArmed = armed[0];
                                armed[0] = false;
                                v.animate().scaleX(1f).scaleY(1f).setDuration(100L).start();
                                if (wasArmed && !event.isCanceled() && !selectedOnce[0] && !PopupOptimizer.isClosing(dialog)) {
                                    selectedOnce[0] = true;
                                    if ("preview".equals(key)) {
                                        PopupOptimizer.dismissImmediate(dialog, false);
                                    } else {
                                        PopupOptimizer.dismissAnimated(dialog, false);
                                    }
                                    onSelect.accept(key);
                                }
                            }
                            return true;
                        }
                        if (event.getAction() != KeyEvent.ACTION_DOWN) {
                            return false;
                        }
                        int col = idx % cols;
                        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                            if (col > 0 && cells[idx - 1] != null) cells[idx - 1].requestFocus();
                            return true;
                        }
                        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                            if (col + 1 < cols && idx + 1 < count && cells[idx + 1] != null) cells[idx + 1].requestFocus();
                            return true;
                        }
                        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                            if (idx - cols >= 0 && cells[idx - cols] != null) cells[idx - cols].requestFocus();
                            return true;
                        }
                        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                            if (idx + cols < count && cells[idx + cols] != null) {
                                cells[idx + cols].requestFocus();
                            } else if (col == 1 && idx + 1 < count && cells[idx + 1] != null) {
                                cells[idx + 1].requestFocus();
                            }
                            return true;
                        }
                        return false;
                    }
                });

                cell.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (selectedOnce[0] || PopupOptimizer.isClosing(dialog)) return;
                        selectedOnce[0] = true;
                        if ("preview".equals(key)) {
                            PopupOptimizer.dismissImmediate(dialog, false);
                        } else {
                            PopupOptimizer.dismissAnimated(dialog, false);
                        }
                        onSelect.accept(key);
                    }
                });
            }

            card.addView(rowLayout, rowLp);
        }

        Window window = dialog.getWindow();
        Window.Callback originalCallback = window == null ? null : window.getCallback();
        Backdrop.wrap(activity, dialog, card, true, 0);
        if (!attachWindowCallback && window != null && originalCallback != null) {
            window.setCallback(originalCallback);
        }
        View content = dialog.findViewById(android.R.id.content);
        if (content != null) content.setOnClickListener(v -> PopupOptimizer.dismissAnimated(dialog, true));

        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface d) {
                if (anchor != null) {
                    anchor.requestFocus();
                }
            }
        });

        dialog.show();

        final TextView targetFocus = initialFocus != null ? initialFocus : (cells.length > 0 ? cells[0] : null);
        if (targetFocus != null) {
            targetFocus.requestFocus();
        }
        card.post(new Runnable() {
            @Override
            public void run() {
                focusPreviewReady[0] = true;
            }
        });
    }

    /**
     * Replaces WallpaperPopup.listMenu with a shared-glass 2-column grid when keys.length > 6
     * so 12-item transition menus and 13-item picker menus never overflow the 540dp TV screen.
     */
    public static void showWallpaperListMenu(
        final WallpaperPopup popup,
        final View anchor,
        final String[] keys,
        final String current,
        final Function<String, String> labelFn,
        final Consumer<String> onChoose
    ) {
        if (popup == null || anchor == null || popup.activity == null
                || popup.activity.isFinishing() || popup.activity.isDestroyed()
                || popup.effectMenu != null || !(popup.root instanceof FrameLayout)) {
            return;
        }
        final FrameLayout rootLayout = (FrameLayout) popup.root;
        final Activity activity = popup.activity;
        final float dp = popup.dp;
        final int count = keys != null ? keys.length : 0;
        if (count == 0) return;

        final int cols = count > 6 ? 2 : 1;
        final int rowsCount = (count + cols - 1) / cols;

        final FrameLayout outerShell = new FrameLayout(activity);
        outerShell.setClipChildren(false);
        int shellPad = Math.round(5 * dp);
        outerShell.setPadding(shellPad, shellPad, shellPad, shellPad);

        final LinearLayout menuBox = new LinearLayout(activity);
        menuBox.setOrientation(LinearLayout.VERTICAL);
        menuBox.setClipChildren(false);

        float cornerPx = Math.round(17 * dp);
        menuBox.setBackground(ClearGlass.panel(cornerPx, dp));

        int boxPad = Math.round(8 * dp);
        menuBox.setPadding(boxPad, boxPad, boxPad, boxPad);

        final TextView[] cells = new TextView[count];
        TextView selectedView = null;

        int cellW = Math.round((cols == 2 ? 198 : 202) * dp);
        int cellH = Math.round(34 * dp);
        int colGap = Math.round(6 * dp);
        int rowGap = Math.round(4 * dp);
        int cellPadH = Math.round(12 * dp);

        for (int r = 0; r < rowsCount; r++) {
            LinearLayout rowLayout = new LinearLayout(activity);
            rowLayout.setOrientation(LinearLayout.HORIZONTAL);
            rowLayout.setClipChildren(false);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            );
            if (r > 0) {
                rowLp.topMargin = rowGap;
            }

            for (int c = 0; c < cols; c++) {
                final int idx = r * cols + c;
                if (idx >= count) break;
                final String key = keys[idx];
                final boolean isSelected = key.equals(current);

                final TextView cell = new TextView(activity);
                String rawLabel = labelFn.apply(key);
                cell.setText(rawLabel);
                cell.setContentDescription(rawLabel);
                cell.setTextSize(13.0f);
                cell.setTypeface(Typeface.create(isSelected ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
                cell.setFontFeatureSettings("tnum");
                cell.setTextColor(isSelected ? 0xFFFFFFFF : 0xE6F4F7FC);
                cell.setSingleLine(true);
                cell.setEllipsize(TextUtils.TruncateAt.END);
                cell.setIncludeFontPadding(false);
                cell.setGravity(Gravity.CENTER_VERTICAL);
                cell.setPadding(cellPadH, 0, cellPadH, 0);
                cell.setCompoundDrawablesRelativeWithIntrinsicBounds(
                    new StatusIndicatorDrawable(dp, isSelected), null, null, null
                );
                cell.setCompoundDrawablePadding(Math.round(8 * dp));
                ClearGlass.shadow(cell, dp);
                cell.setFocusable(true);
                cell.setClickable(true);
                cell.setSelected(isSelected);
                cell.setBackground(new ClearGlass.Plate(Math.round(11 * dp), dp, -1.0f));

                LinearLayout.LayoutParams cellLp = new LinearLayout.LayoutParams(cellW, cellH);
                if (c > 0) {
                    cellLp.leftMargin = colGap;
                }
                rowLayout.addView(cell, cellLp);
                cells[idx] = cell;

                if (isSelected) {
                    selectedView = cell;
                }

                final boolean[] armed = new boolean[]{false};
                cell.setOnFocusChangeListener(new View.OnFocusChangeListener() {
                    @Override
                    public void onFocusChange(View v, boolean hasFocus) {
                        if (!hasFocus && armed[0]) {
                            armed[0] = false;
                            v.animate().scaleX(1f).scaleY(1f).setDuration(100L).start();
                        }
                    }
                });
                cell.setOnKeyListener(new View.OnKeyListener() {
                    @Override
                    public boolean onKey(View v, int keyCode, KeyEvent event) {
                        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE) {
                            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
                                closeWallpaperListMenu(popup, anchor);
                            }
                            return true;
                        }
                        if (isConfirmKey(keyCode)) {
                            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                                armed[0] = true;
                                v.animate().scaleX(0.98f).scaleY(0.98f).setDuration(100L).start();
                            } else if (event.getAction() == KeyEvent.ACTION_UP) {
                                boolean wasArmed = armed[0];
                                armed[0] = false;
                                v.animate().scaleX(1f).scaleY(1f).setDuration(100L).start();
                                if (wasArmed && !event.isCanceled()) {
                                    closeWallpaperListMenu(popup, anchor);
                                    onChoose.accept(key);
                                }
                            }
                            return true;
                        }
                        if (event.getAction() != KeyEvent.ACTION_DOWN) {
                            return false;
                        }
                        int col = idx % cols;
                        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                            if (col > 0 && cells[idx - 1] != null) cells[idx - 1].requestFocus();
                            return true;
                        }
                        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                            if (col + 1 < cols && idx + 1 < count && cells[idx + 1] != null) cells[idx + 1].requestFocus();
                            return true;
                        }
                        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                            if (idx - cols >= 0 && cells[idx - cols] != null) cells[idx - cols].requestFocus();
                            return true;
                        }
                        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                            if (idx + cols < count && cells[idx + cols] != null) {
                                cells[idx + cols].requestFocus();
                            } else if (col == 1 && idx + 1 < count && cells[idx + 1] != null) {
                                cells[idx + 1].requestFocus();
                            }
                            return true;
                        }
                        return false;
                    }
                });

                cell.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        closeWallpaperListMenu(popup, anchor);
                        onChoose.accept(key);
                    }
                });
            }

            rowLayout.setAlpha(0f);
            rowLayout.setTranslationY(6 * dp);
            rowLayout.animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(r * 24L)
                .setDuration(220L)
                .setInterpolator(PopupOptimizer.ENTRANCE_EASE)
                .start();

            menuBox.addView(rowLayout, rowLp);
        }

        outerShell.addView(menuBox, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ));

        FontChoice.apply(outerShell);
        outerShell.measure(0, 0);
        int[] anchorLoc = new int[2];
        int[] rootLoc = new int[2];
        anchor.getLocationInWindow(anchorLoc);
        rootLayout.getLocationInWindow(rootLoc);

        int marginEdge = Math.round(16 * dp);
        int gapAbove = Math.round(12 * dp);
        int desiredLeft = (anchorLoc[0] - rootLoc[0]) + anchor.getWidth() / 2 - outerShell.getMeasuredWidth() / 2;
        int maxLeft = rootLayout.getWidth() > 0
            ? Math.max(marginEdge, rootLayout.getWidth() - outerShell.getMeasuredWidth() - marginEdge)
            : desiredLeft;
        int clampedLeft = Math.max(marginEdge, Math.min(desiredLeft, maxLeft));
        int clampedTop = Math.max(marginEdge, (anchorLoc[1] - rootLoc[1]) - outerShell.getMeasuredHeight() - gapAbove);

        View backdrop = rootLayout.getChildAt(0);
        if (backdrop instanceof ImageView && ((ImageView) backdrop).getScaleType() == ImageView.ScaleType.FIT_XY) {
            ImageView image = (ImageView) backdrop;
            if (image.getDrawable() instanceof BitmapDrawable) {
                Bitmap bitmap = ((BitmapDrawable) image.getDrawable()).getBitmap();
                if (bitmap != null && !bitmap.isRecycled() && rootLayout.getWidth() > 0 && rootLayout.getHeight() > 0) {
                    menuBox.setBackground(new WallpaperMenuGlass(bitmap, image.getColorFilter(), cornerPx, dp,
                        rootLayout.getWidth(), rootLayout.getHeight(), clampedLeft + shellPad, clampedTop + shellPad));
                }
            }
        }

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        );
        lp.leftMargin = clampedLeft;
        lp.topMargin = clampedTop;

        rootLayout.addView(outerShell, lp);
        popup.effectMenu = outerShell;

        outerShell.setAlpha(0f);
        outerShell.setScaleX(0.95f);
        outerShell.setScaleY(0.95f);
        outerShell.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(250L)
            .setInterpolator(PopupOptimizer.ENTRANCE_EASE)
            .withLayer()
            .start();

        TextView focusTarget = selectedView != null ? selectedView : cells[0];
        if (focusTarget != null) {
            focusTarget.requestFocus();
        }
    }

    private static final class WallpaperMenuGlass extends Drawable {
        final Bitmap bitmap;
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        final RectF rect = new RectF();
        final Drawable glass;
        final float radius;
        WallpaperMenuGlass(Bitmap bitmap, ColorFilter tint, float radius, float dp, int width, int height, int left, int top) {
            this.bitmap = bitmap; this.radius = radius; glass = ClearGlass.panel(radius, dp);
            BitmapShader shader = new BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            Matrix matrix = new Matrix();
            matrix.setScale(width / (float) bitmap.getWidth(), height / (float) bitmap.getHeight());
            matrix.postTranslate(-left, -top); shader.setLocalMatrix(matrix);
            paint.setShader(shader); paint.setColorFilter(tint);
        }
        public void draw(Canvas canvas) {
            if (!bitmap.isRecycled()) {
                rect.set(getBounds()); canvas.drawRoundRect(rect, radius, radius, paint);
            }
            glass.setBounds(getBounds()); glass.draw(canvas);
        }
        public void setAlpha(int alpha) { paint.setAlpha(alpha); glass.setAlpha(alpha); invalidateSelf(); }
        public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
        public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private static final class StatusIndicatorDrawable extends Drawable {
        private final float dp;
        private final boolean active;
        private final int sizePx;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path checkPath = new Path();

        StatusIndicatorDrawable(float dp, boolean active) {
            this.dp = dp;
            this.active = active;
            this.sizePx = Math.max(12, Math.round(15 * dp));
            this.paint.setStrokeCap(Paint.Cap.ROUND);
            this.paint.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override public int getIntrinsicWidth() { return sizePx; }
        @Override public int getIntrinsicHeight() { return sizePx; }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float cx = b.exactCenterX();
            float cy = b.exactCenterY();
            float r = Math.min(b.width(), b.height()) * 0.44f;

            if (active) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0x36D8ECFF);
                canvas.drawCircle(cx, cy, r, paint);

                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1.2f, 1.35f * dp));
                paint.setColor(0xF2FFFFFF);
                canvas.drawCircle(cx, cy, r, paint);

                checkPath.reset();
                checkPath.moveTo(cx - r * 0.42f, cy + r * 0.03f);
                checkPath.lineTo(cx - r * 0.08f, cy + r * 0.36f);
                checkPath.lineTo(cx + r * 0.46f, cy - r * 0.28f);
                paint.setStrokeWidth(Math.max(1.4f, 1.55f * dp));
                paint.setColor(0xFFFFFFFF);
                canvas.drawPath(checkPath, paint);
            } else {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1.0f, 1.15f * dp));
                paint.setColor(0x42FFFFFF);
                canvas.drawCircle(cx, cy, r * 0.86f, paint);
            }
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter colorFilter) { paint.setColorFilter(colorFilter); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    public static void closeWallpaperListMenu(WallpaperPopup popup, View anchor) {
        if (popup == null) return;
        View menu = popup.effectMenu;
        popup.effectMenu = null;
        if (menu != null) {
            ViewParent parent = menu.getParent();
            if (parent instanceof ViewGroup) {
                ((ViewGroup) parent).removeView(menu);
            }
        }
        if (anchor != null) {
            anchor.requestFocus();
        }
    }

    private static boolean isConfirmKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_DPAD_CENTER
            || keyCode == KeyEvent.KEYCODE_ENTER
            || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
            || keyCode == KeyEvent.KEYCODE_SPACE;
    }

    // =========================================================================
    // Ambient Screensaver Engine (Glass Clock HUD + OLED Care)
    // =========================================================================

    private static volatile Handler sAmbientHandler;
    private static Handler ambientHandler() {
        Handler h = sAmbientHandler;
        if (h == null) {
            Looper l = Looper.getMainLooper();
            if (l != null) {
                h = new Handler(l);
                sAmbientHandler = h;
            }
        }
        return h;
    }
    private static WeakReference<Activity> sAmbientActivityRef;
    private static volatile long sLastUserActivityMs = 0L;
    private static volatile boolean sAmbientActive = false;
    private static int sConsumeWakeKeyCode = -1;
    private static int sBurnInStep = 0;
    private static Runnable sAmbientPreviewRunnable;
    private static final Runnable sClearWakeKeyRunnable = new Runnable() {
        @Override
        public void run() {
            sConsumeWakeKeyCode = -1;
        }
    };

    private static final Runnable sAmbientCheckRunnable = new Runnable() {
        @Override
        public void run() {
            Activity act = sAmbientActivityRef != null ? sAmbientActivityRef.get() : null;
            if (act == null || act.isFinishing() || act.isDestroyed()) return;
            if (act instanceof MainActivity && !((MainActivity) act).started) return;
            int timeoutSec = getAmbientTimeoutSec(act);
            if (timeoutSec <= 0) return;

            if (sAmbientActive) {
                if (!act.hasWindowFocus()) {
                    exitAmbientMode(act, false);
                }
                return;
            }

            long now = SystemClock.uptimeMillis();
            long idleMs = now - sLastUserActivityMs;
            long targetMs = timeoutSec * 1000L;
            if (idleMs >= targetMs) {
                if (canEnterAmbient(act)) {
                    enterAmbientMode(act);
                } else if (!(act instanceof MainActivity) || ((MainActivity) act).started) {
                    sLastUserActivityMs = now;
                    Handler ah = ambientHandler();
                    if (ah != null) ah.postDelayed(this, 15000L);
                }
            } else {
                long remaining = Math.max(5000L, targetMs - idleMs);
                Handler ah = ambientHandler();
                if (ah != null) ah.postDelayed(this, remaining);
            }
        }
    };

    private static final Runnable sAmbientRotateRunnable = new Runnable() {
        @Override
        public void run() {
            Activity act = sAmbientActivityRef != null ? sAmbientActivityRef.get() : null;
            if (!sAmbientActive || act == null || act.isFinishing() || act.isDestroyed()) {
                return;
            }
            if (!act.hasWindowFocus()) {
                exitAmbientMode(act, false);
                return;
            }
            WallpaperCollectionHelper.rotateWallpaperSilent(act);

            if (act instanceof MainActivity) {
                FrameLayout root = ((MainActivity) act).root;
                if (root != null) {
                    View hud = root.findViewWithTag(TAG_AMBIENT_HUD);
                    if (hud != null) {
                        float dp = act.getResources().getDisplayMetrics().density;
                        sBurnInStep = (sBurnInStep + 1) & 3;
                        float dx = ((sBurnInStep == 1 || sBurnInStep == 2) ? 6.0f : -4.0f) * dp;
                        float dy = ((sBurnInStep >= 2) ? -4.0f : 3.0f) * dp;
                        hud.animate()
                            .translationX(dx)
                            .translationY(dy)
                            .setDuration(900L)
                            .setInterpolator(new DecelerateInterpolator(1.5f))
                            .withLayer()
                            .start();
                    }
                }
            }
            Handler ah = ambientHandler();
            if (ah != null) ah.postDelayed(this, 25000L);
        }
    };

    public static boolean isAmbientActive() {
        return sAmbientActive;
    }

    public static int getAmbientTimeoutSec(Context context) {
        if (context == null) return DEFAULT_AMBIENT_TIMEOUT_SEC;
        return context.getSharedPreferences("launcher_settings", Context.MODE_PRIVATE)
            .getInt(KEY_AMBIENT_TIMEOUT, DEFAULT_AMBIENT_TIMEOUT_SEC);
    }

    public static void setAmbientTimeoutSec(Context context, int sec) {
        if (context == null) return;
        context.getSharedPreferences("launcher_settings", Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_AMBIENT_TIMEOUT, Math.max(0, sec))
            .apply();
    }

    public static String ambientTimeoutLabel(int sec, boolean vi) {
        if (sec <= 0) return vi ? "Tắt" : "Off";
        int min = Math.max(1, sec / 60);
        return vi ? (min + " phút") : (min + " min");
    }

    public static String ambientOptionLabel(int sec, boolean vi) {
        if (sec <= 0) return vi ? "Tắt chế độ chờ" : "Off";
        int min = Math.max(1, sec / 60);
        return vi ? ("Sau " + min + " phút") : ("After " + min + " min");
    }

    public static void stopAmbient(Activity activity) {
        Activity current = sAmbientActivityRef != null ? sAmbientActivityRef.get() : null;
        if (activity != null && current != null && current != activity) {
            return;
        }
        Handler ah = ambientHandler();
        if (ah != null) {
            ah.removeCallbacks(sAmbientCheckRunnable);
            ah.removeCallbacks(sAmbientRotateRunnable);
            ah.removeCallbacks(sClearWakeKeyRunnable);
            if (sAmbientPreviewRunnable != null) {
                ah.removeCallbacks(sAmbientPreviewRunnable);
            }
        }
        sAmbientPreviewRunnable = null;
        sConsumeWakeKeyCode = -1;
        boolean wasActive = sAmbientActive;
        sAmbientActive = false;
        Activity target = activity != null ? activity : current;
        if (wasActive && target != null) {
            if (target instanceof MainActivity && !target.isDestroyed()) {
                MainActivity main = (MainActivity) target;
                if (main.grid != null) {
                    main.grid.animate().cancel();
                    main.grid.setAlpha(1f);
                }
                if (main.glass != null) {
                    boolean showFocus = main.grid != null && main.grid.hasFocus() && main.glassShown;
                    main.glass.animate().cancel();
                    main.glass.setVisibility(View.VISIBLE);
                    main.glass.setAlpha(showFocus ? 1f : 0f);
                }
                if (main.root != null) {
                    View clockPill = main.root.findViewWithTag("clock_pill_dock");
                    if (clockPill != null) {
                        clockPill.animate().cancel();
                        clockPill.setAlpha(1f);
                    }
                    View hud = main.root.findViewWithTag(TAG_AMBIENT_HUD);
                    if (hud != null) {
                        hud.animate().cancel();
                        main.root.removeView(hud);
                    }
                }
            }
            DockStats.setAmbient(target, false);
        }
        if (activity == null || current == activity) {
            sAmbientActivityRef = null;
        }
    }

    public static void scheduleAmbientCheck(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        sAmbientActivityRef = new WeakReference<>(activity);
        sLastUserActivityMs = SystemClock.uptimeMillis();
        Handler ah = ambientHandler();
        if (ah != null) ah.removeCallbacks(sAmbientCheckRunnable);
        int timeoutSec = getAmbientTimeoutSec(activity);
        if (timeoutSec > 0 && !sAmbientActive && ah != null) {
            ah.postDelayed(sAmbientCheckRunnable, timeoutSec * 1000L);
        }
    }

    private static boolean canEnterAmbient(Activity activity) {
        if (!(activity instanceof MainActivity)) return false;
        if (activity.isFinishing() || activity.isDestroyed() || !activity.hasWindowFocus()) return false;
        MainActivity main = (MainActivity) activity;
        if (!main.started || main.reordering || main.dockEditing || main.openPopup != null) return false;
        if (main.appLibrary != null && !main.appLibrary.closed
                && main.appLibrary.popup != null && main.appLibrary.popup.isShowing()) {
            return false;
        }
        if (main.cardPrompt != null && main.cardPrompt.isShowing()) {
            return false;
        }
        return main.root != null && main.grid != null;
    }

    /**
     * Hooked in MainActivity.dispatchKeyEvent. Tracks user activity for idle timer and
     * intercepts the first remote key press to wake smoothly from Ambient Screensaver Mode.
     */
    public static boolean interceptAmbientKeyEvent(Activity activity, KeyEvent event) {
        if (activity == null || event == null) return false;
        sAmbientActivityRef = new WeakReference<>(activity);
        sLastUserActivityMs = SystemClock.uptimeMillis();

        int keyCode = event.getKeyCode();
        int action = event.getAction();

        if (sAmbientActive) {
            if (action == KeyEvent.ACTION_DOWN) {
                sConsumeWakeKeyCode = keyCode;
                Handler ah = ambientHandler();
                if (ah != null) {
                    ah.removeCallbacks(sClearWakeKeyRunnable);
                    ah.postDelayed(sClearWakeKeyRunnable, 1500L);
                }
                exitAmbientMode(activity, false);
            }
            return true;
        }

        if (sConsumeWakeKeyCode != -1) {
            if (keyCode == sConsumeWakeKeyCode) {
                if (action == KeyEvent.ACTION_UP || event.isCanceled()) {
                    sConsumeWakeKeyCode = -1;
                    Handler ah = ambientHandler();
                    if (ah != null) ah.removeCallbacks(sClearWakeKeyRunnable);
                }
                return true;
            }
            sConsumeWakeKeyCode = -1;
            Handler ah = ambientHandler();
            if (ah != null) ah.removeCallbacks(sClearWakeKeyRunnable);
        }

        if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
            scheduleAmbientCheck(activity);
        }
        return false;
    }

    public static void enterAmbientMode(final Activity activity) {
        if (!(activity instanceof MainActivity)) return;
        final MainActivity main = (MainActivity) activity;
        if (main.isFinishing() || main.isDestroyed() || main.root == null || main.grid == null) return;

        sAmbientActivityRef = new WeakReference<>(activity);
        sAmbientActive = true;
        DockStats.setAmbient(activity, true);
        HomeDepthMotion.reset(main);
        sBurnInStep = 0;
        Handler ah = ambientHandler();
        if (ah != null) {
            ah.removeCallbacks(sAmbientCheckRunnable);
            ah.removeCallbacks(sAmbientRotateRunnable);
        }

        final FrameLayout root = main.root;
        final float dp = activity.getResources().getDisplayMetrics().density;

        View existingHud = root.findViewWithTag(TAG_AMBIENT_HUD);
        if (existingHud != null) {
            root.removeView(existingHud);
        }

        main.grid.animate()
            .alpha(0f)
            .setDuration(520L)
            .setInterpolator(new DecelerateInterpolator(1.6f))
            .withLayer()
            .start();

        if (main.glass != null) {
            main.glass.animate().cancel();
            main.glass.setAlpha(0f);
            main.glass.setVisibility(View.INVISIBLE);
        }

        View clockPill = root.findViewWithTag("clock_pill_dock");
        if (clockPill != null) {
            clockPill.animate().cancel();
            clockPill.setAlpha(0f);
        }

        final FrameLayout hudOuter = new FrameLayout(activity);
        hudOuter.setTag(TAG_AMBIENT_HUD);
        int shellPad = Math.round(5 * dp);
        hudOuter.setPadding(shellPad, shellPad, shellPad, shellPad);

        final LinearLayout hudCard = new LinearLayout(activity);
        hudCard.setOrientation(LinearLayout.VERTICAL);
        float innerRadiusPx = Math.round(19 * dp);
        hudCard.setBackground(ClearGlass.panel(innerRadiusPx, dp));
        int padH = Math.round(22 * dp);
        int padV = Math.round(16 * dp);
        hudCard.setPadding(padH, padV, padH, padV);

        TextClock bigClock = new TextClock(activity);
        bigClock.setFormat12Hour("HH:mm:ss");
        bigClock.setFormat24Hour("HH:mm:ss");
        bigClock.setTextSize(42.0f);
        bigClock.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        bigClock.setFontFeatureSettings("tnum");
        bigClock.setLetterSpacing(-0.02f);
        bigClock.setTextColor(0xFFFAFBFF);
        bigClock.setIncludeFontPadding(false);
        bigClock.setSingleLine(true);
        ClearGlass.shadow(bigClock, dp);
        hudCard.addView(bigClock, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ));

        LinearLayout metaRow = new LinearLayout(activity);
        metaRow.setOrientation(LinearLayout.HORIZONTAL);
        metaRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        );
        metaLp.topMargin = Math.round(4 * dp);

        TextClock dateClock = new TextClock(activity);
        String datePattern = "dd/MM/yyyy";
        dateClock.setFormat12Hour(datePattern);
        dateClock.setFormat24Hour(datePattern);
        dateClock.setTextSize(12.0f);
        dateClock.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        dateClock.setFontFeatureSettings("tnum");
        dateClock.setTextColor(0xE6E8F0FA);
        dateClock.setSingleLine(true);
        metaRow.addView(dateClock);

        hudCard.addView(metaRow, metaLp);

        hudOuter.addView(hudCard, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ));

        FrameLayout.LayoutParams hudLp = new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM | Gravity.START
        );
        hudLp.leftMargin = Math.round(38 * dp);
        hudLp.bottomMargin = Math.round(34 * dp);
        FontChoice.apply(hudOuter);
        root.addView(hudOuter, hudLp);

        hudOuter.setAlpha(0f);
        hudOuter.setTranslationY(12 * dp);
        hudOuter.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(460L)
            .setInterpolator(new DecelerateInterpolator(1.7f))
            .withLayer()
            .start();

        if (ah != null) ah.postDelayed(sAmbientRotateRunnable, 25000L);
    }

    public static void exitAmbientMode(final Activity activity, boolean ignoredPlaySound) {
        sAmbientActive = false;
        Handler ah = ambientHandler();
        if (ah != null) ah.removeCallbacks(sAmbientRotateRunnable);
        if (activity == null) return;

        if (activity instanceof MainActivity) {
            final MainActivity main = (MainActivity) activity;
            if (main.grid != null) {
                main.grid.animate()
                    .alpha(1f)
                    .setDuration(220L)
                    .setInterpolator(new DecelerateInterpolator(1.5f))
                    .withLayer()
                    .start();
            }
            if (main.glass != null) {
                boolean showFocus = main.grid != null && main.grid.hasFocus() && main.glassShown;
                main.glass.animate().cancel();
                main.glass.setAlpha(0f);
                main.glass.setVisibility(View.VISIBLE);
                main.glass.invalidate();
                main.glass.animate()
                    .alpha(showFocus ? 1f : 0f)
                    .setDuration(220L)
                    .withLayer()
                    .start();
            }
            if (main.root != null) {
                View clockPill = main.root.findViewWithTag("clock_pill_dock");
                if (clockPill != null) {
                    clockPill.animate()
                        .alpha(1f)
                        .setDuration(220L)
                        .withLayer()
                        .start();
                }
                final View hud = main.root.findViewWithTag(TAG_AMBIENT_HUD);
                if (hud != null) {
                    hud.animate()
                        .alpha(0f)
                        .setDuration(180L)
                        .withLayer()
                        .withEndAction(new Runnable() {
                            @Override
                            public void run() {
                                if (main.root != null) {
                                    main.root.removeView(hud);
                                }
                            }
                        })
                        .start();
                }
            }
        }
        ControlPanelHelper.ensureClockPillVisible(activity);
        DockStats.setAmbient(activity, false);
        scheduleAmbientCheck(activity);
    }

    private static final class DialogWindowCallback implements Window.Callback {
        private final WeakReference<Dialog> dialogRef;
        private final Window.Callback delegate;
        private boolean trackingBack;

        DialogWindowCallback(Dialog dialog, Window.Callback delegate) {
            this.dialogRef = new WeakReference<>(dialog);
            this.delegate = delegate;
        }

        @Override
        public boolean dispatchKeyEvent(KeyEvent event) {
            Dialog dialog = dialogRef.get();
            if (dialog != null && PopupOptimizer.isClosing(dialog)) {
                return true;
            }
            if (event != null && dialog != null) {
                int code = event.getKeyCode();
                if ((code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE)
                        && PopupOptimizer.shouldInterceptBack(dialog)) {
                    Window w = dialog.getWindow();
                    if (w != null && w.superDispatchKeyEvent(event)) {
                        trackingBack = false;
                        return true;
                    }
                    int action = event.getAction();
                    if (action == KeyEvent.ACTION_DOWN) {
                        if (event.getRepeatCount() == 0) {
                            trackingBack = true;
                        }
                        return true;
                    }
                    if (action == KeyEvent.ACTION_UP) {
                        boolean wasTracking = trackingBack;
                        trackingBack = false;
                        if (wasTracking && !event.isCanceled()) {
                            PopupOptimizer.dismissAnimated(dialog, true);
                        }
                        return true;
                    }
                } else if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    trackingBack = false;
                }
            }
            return delegate.dispatchKeyEvent(event);
        }

        @Override public boolean dispatchKeyShortcutEvent(KeyEvent event) { return delegate.dispatchKeyShortcutEvent(event); }
        @Override
        public boolean dispatchTouchEvent(MotionEvent event) {
            Dialog dialog = dialogRef.get();
            if (dialog != null && PopupOptimizer.isClosing(dialog)) return true;
            return delegate.dispatchTouchEvent(event);
        }
        @Override public boolean dispatchTrackballEvent(MotionEvent event) { return delegate.dispatchTrackballEvent(event); }
        @Override public boolean dispatchGenericMotionEvent(MotionEvent event) { return delegate.dispatchGenericMotionEvent(event); }
        @Override public boolean dispatchPopulateAccessibilityEvent(AccessibilityEvent event) { return delegate.dispatchPopulateAccessibilityEvent(event); }
        @Override public View onCreatePanelView(int featureId) { return delegate.onCreatePanelView(featureId); }
        @Override public boolean onCreatePanelMenu(int featureId, Menu menu) { return delegate.onCreatePanelMenu(featureId, menu); }
        @Override public boolean onPreparePanel(int featureId, View view, Menu menu) { return delegate.onPreparePanel(featureId, view, menu); }
        @Override public boolean onMenuOpened(int featureId, Menu menu) { return delegate.onMenuOpened(featureId, menu); }
        @Override public boolean onMenuItemSelected(int featureId, MenuItem item) { return delegate.onMenuItemSelected(featureId, item); }
        @Override public void onWindowAttributesChanged(WindowManager.LayoutParams attrs) { delegate.onWindowAttributesChanged(attrs); }
        @Override public void onContentChanged() { delegate.onContentChanged(); }
        @Override public void onWindowFocusChanged(boolean hasFocus) { delegate.onWindowFocusChanged(hasFocus); }
        @Override public void onAttachedToWindow() { delegate.onAttachedToWindow(); }
        @Override public void onDetachedFromWindow() { delegate.onDetachedFromWindow(); }
        @Override public void onPanelClosed(int featureId, Menu menu) { delegate.onPanelClosed(featureId, menu); }
        @Override public boolean onSearchRequested() { return delegate.onSearchRequested(); }
        @Override public boolean onSearchRequested(SearchEvent searchEvent) { return delegate.onSearchRequested(searchEvent); }
        @Override public ActionMode onWindowStartingActionMode(ActionMode.Callback callback) { return delegate.onWindowStartingActionMode(callback); }
        @Override public ActionMode onWindowStartingActionMode(ActionMode.Callback callback, int type) { return delegate.onWindowStartingActionMode(callback, type); }
        @Override public void onActionModeStarted(ActionMode mode) { delegate.onActionModeStarted(mode); }
        @Override public void onActionModeFinished(ActionMode mode) { delegate.onActionModeFinished(mode); }
    }
}
