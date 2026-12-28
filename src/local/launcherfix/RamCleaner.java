package local.launcherfix;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Toast;
import com.gathin.tvhome.ControlCenter;
import com.gathin.tvhome.MainActivity;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Smart low-RAM booster for Android TV: trims launcher caches AND closes safe non-essential
 * background apps via KILL_BACKGROUND_PROCESSES while explicitly preserving the active music app
 * (BitChord, Spotify, SmartTube, etc.), launcher, IME, and core TV system services.
 */
final class RamCleaner {
    static final class Report {
        final long freedMb;
        final long freeAfterMb;
        final int pctFree;
        final int closedApps;
        final String protectedMusicLabel;

        Report(long freedMb, long freeAfterMb, int pctFree, int closedApps, String protectedMusicLabel) {
            this.freedMb = freedMb;
            this.freeAfterMb = freeAfterMb;
            this.pctFree = pctFree;
            this.closedApps = closedApps;
            this.protectedMusicLabel = protectedMusicLabel == null ? "" : protectedMusicLabel;
        }
    }

    interface Callback {
        void onCleaned(Report report);
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    private static final ThreadPoolExecutor WORKER = createWorker();

    private static ThreadPoolExecutor createWorker() {
        ThreadPoolExecutor exec = new ThreadPoolExecutor(1, 1, 20L, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(), task -> {
                Thread t = new Thread(() -> {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                    task.run();
                }, "liquid-ram-clean");
                t.setDaemon(true);
                return t;
            });
        exec.allowCoreThreadTimeOut(true);
        return exec;
    }

    private RamCleaner() {}

    static void clean(Activity activity, ControlCenter center, boolean vi, Callback callback) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        if (!RUNNING.compareAndSet(false, true)) return;

        final Context app = activity.getApplicationContext() != null ? activity.getApplicationContext() : activity;
        final long beforeMb = ControlPanelHelper.queryAvailableRamMb(app, null);

        // Identify currently active music app so we NEVER interrupt music playback.
        String activeMusicPkg = "";
        String activeMusicLabel = "";
        DockMusicPill.Snapshot snap = DockMusicPill.latestSnapshot(activity);
        if (snap != null && snap.connected && snap.response != null
                && !snap.response.source.isEmpty() && !snap.response.title.isEmpty()) {
            activeMusicPkg = snap.response.source;
            activeMusicLabel = snap.response.sourceLabel();
            if (activeMusicLabel == null || activeMusicLabel.isEmpty()) activeMusicLabel = activeMusicPkg;
        }
        if (activeMusicPkg.isEmpty()) {
            // Query DirectHub BEFORE MemoryTrimmer.trim(..., 80) tears down idle media bindings.
            String[] directActive = SpotifyMetadata.activeDirectPackageAndLabel();
            if (directActive != null) {
                activeMusicPkg = directActive[0];
                activeMusicLabel = directActive[1];
            }
        }
        final String protectedMusicPkg = activeMusicPkg;
        final String protectedMusicLabel = activeMusicLabel;

        // Trim launcher's own caches on UI thread first.
        if (activity instanceof MainActivity) {
            MemoryTrimmer.trim((MainActivity) activity, 80);
        } else {
            ImageCache.trim(80);
        }
        if (center != null) {
            ControlPanelHelper.refreshRamStatus(center);
        }

        WORKER.execute(() -> {
            String musicPkg = protectedMusicPkg;
            String musicLabel = protectedMusicLabel;
            if (musicPkg.isEmpty()) {
                String[] active = SpotifyMetadata.activeDirectPackageAndLabel();
                if (active != null) {
                    musicPkg = active[0];
                    musicLabel = active[1];
                }
            }
            final String finalMusicLabel = musicLabel;
            int closedApps = 0;
            try {
                ActivityManager am = (ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
                String launcherPkg = app.getPackageName();
                String imePkg = resolveDefaultImePackage(app);
                if (am != null) {
                    java.util.HashSet<String> running = new java.util.HashSet<>();
                    LinkedHashSet<String> targets = collectCleanablePackages(app, am, launcherPkg, musicPkg, imePkg, running);
                    for (String pkg : targets) {
                        try {
                            am.killBackgroundProcesses(pkg);
                            // Installed-but-idle apps are also asked to stop; only count real processes.
                            if (running.contains(pkg)) closedApps++;
                        } catch (RuntimeException ignored) {}
                    }
                }
                System.gc();
                try { Thread.sleep(240L); } catch (InterruptedException ignored) {}
            } finally {
                RUNNING.set(false);
            }

            final int[] pctAfter = new int[]{0};
            final long afterMb = ControlPanelHelper.queryAvailableRamMb(app, pctAfter);
            final long freedMb = (beforeMb >= 0L && afterMb > beforeMb) ? (afterMb - beforeMb) : 0L;
            final Report report = new Report(freedMb, afterMb, pctAfter[0], closedApps, finalMusicLabel);

            MAIN.post(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (center != null) ControlPanelHelper.refreshRamStatus(center);
                if (callback != null) callback.onCleaned(report);
                String msg = RamCleanerPolicy.formatResultToast(
                    report.freedMb, report.freeAfterMb, report.pctFree,
                    report.closedApps, report.protectedMusicLabel, vi);
                Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show();
            });
        });
    }

    private static LinkedHashSet<String> collectCleanablePackages(Context app, ActivityManager am,
                                                                  String launcherPkg, String musicPkg, String imePkg,
                                                                  java.util.Set<String> running) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        try {
            List<ActivityManager.RunningAppProcessInfo> procs = am.getRunningAppProcesses();
            if (procs != null) {
                for (ActivityManager.RunningAppProcessInfo proc : procs) {
                    if (proc == null || proc.pkgList == null) continue;
                    if (proc.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE) continue;
                    for (String pkg : proc.pkgList) {
                        if (!RamCleanerPolicy.shouldPreservePackage(pkg, launcherPkg, musicPkg, imePkg)) {
                            out.add(pkg);
                            running.add(pkg);
                        }
                    }
                }
            }
        } catch (RuntimeException ignored) {}

        // Also scan installed non-system user apps (Android 10+ hides other procs from getRunningAppProcesses).
        try {
            PackageManager pm = app.getPackageManager();
            List<ApplicationInfo> installed = pm.getInstalledApplications(0);
            if (installed != null) {
                for (ApplicationInfo ai : installed) {
                    if (ai == null || ai.packageName == null) continue;
                    boolean isSystem = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                        && (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0;
                    if (isSystem) continue;
                    if (!RamCleanerPolicy.shouldPreservePackage(ai.packageName, launcherPkg, musicPkg, imePkg)) {
                        out.add(ai.packageName);
                    }
                }
            }
        } catch (RuntimeException ignored) {}
        return out;
    }

    private static String resolveDefaultImePackage(Context app) {
        try {
            String ime = Settings.Secure.getString(app.getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
            if (ime != null) {
                int slash = ime.indexOf('/');
                if (slash > 0) return ime.substring(0, slash);
            }
        } catch (Throwable ignored) {}
        return "";
    }
}
