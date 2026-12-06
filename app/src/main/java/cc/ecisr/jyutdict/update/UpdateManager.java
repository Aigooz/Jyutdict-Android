package cc.ecisr.jyutdict.update;

import android.Manifest;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;

import androidx.core.content.FileProvider;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.NetworkType;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.concurrent.TimeUnit;

import cc.ecisr.jyutdict.SettingsActivity;

public final class UpdateManager {
    private static final String TAG = "UpdateManager";
    private static final String UNIQUE_WORK_NAME = "jyutdict_private_update_check";
    private static final int INSTALL_CALLBACK_REQUEST_CODE = 9101;

    private UpdateManager() {}

    /** Android 8 and later only open a sideloaded APK after the user grants that right. */
    public static boolean canInstallApk(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true;
        return context.getPackageManager().canRequestPackageInstalls();
    }

    public static Intent installPermissionIntent(Context context) {
        return new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.fromParts("package", context.getPackageName(), null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    public static void openInstallPermissionPage(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        try {
            context.startActivity(installPermissionIntent(context));
        } catch (RuntimeException exception) {
            Log.w(TAG, "Install permission settings are unavailable", exception);
        }
    }

    /**
     * Uses PackageInstaller first. The fallback is resolved afresh and accepted
     * only when it is a system package holding the privileged install permission.
     */
    public static boolean installDownloadedUpdate(Context context, File apk) {
        if (apk == null || !apk.isFile()) return false;
        try {
            if (startPackageInstaller(context, apk)) return true;
        } catch (Exception exception) {
            Log.w(TAG, "PackageInstaller session failed", exception);
        }
        return launchSystemInstaller(context, apk);
    }

    static Intent systemInstallerIntent(Context context, Uri apkUri) {
        Intent base = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(apkUri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_ACTIVITY_NEW_TASK);
        PackageManager manager = context.getPackageManager();
        List<ResolveInfo> candidates =
                manager.queryIntentActivities(base, PackageManager.MATCH_DEFAULT_ONLY);
        if (candidates == null) return null;
        for (ResolveInfo candidate : candidates) {
            if (candidate.activityInfo == null) continue;
            ApplicationInfo application = candidate.activityInfo.applicationInfo;
            if (application == null) continue;
            String packageName = application.packageName;
            if (packageName == null || candidate.activityInfo.name == null) continue;
            int systemFlags = ApplicationInfo.FLAG_SYSTEM
                    | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP;
            boolean isSystem = (application.flags & systemFlags) != 0;
            boolean mayInstallPackages =
                    manager.checkPermission(Manifest.permission.INSTALL_PACKAGES,
                            packageName) == PackageManager.PERMISSION_GRANTED;
            if (!isSystem || !mayInstallPackages) continue;
            return new Intent(base).setComponent(new ComponentName(
                    packageName, candidate.activityInfo.name));
        }
        return null;
    }

    private static boolean startPackageInstaller(Context context, File apk)
            throws Exception {
        PackageInstaller installer = context.getPackageManager().getPackageInstaller();
        if (installer == null) return false;
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(context.getPackageName());
        params.setSize(apk.length());
        int sessionId = installer.createSession(params);
        PackageInstaller.Session session = installer.openSession(sessionId);
        if (session == null) {
            installer.abandonSession(sessionId);
            throw new IllegalStateException("Cannot open package installer session");
        }
        boolean committed = false;
        try {
            try (OutputStream output =
                         session.openWrite("base.apk", 0, apk.length());
                 InputStream input = new FileInputStream(apk)) {
                byte[] buffer = new byte[65536];
                int length;
                while ((length = input.read(buffer)) != -1) {
                    if (Thread.currentThread().isInterrupted()) {
                        throw new InterruptedException("Install cancelled");
                    }
                    output.write(buffer, 0, length);
                }
                output.flush();
                session.fsync(output);
            }
            session.commit(installCallback(context).getIntentSender());
            committed = true;
            return true;
        } finally {
            if (!committed) session.abandon();
            session.close();
        }
    }

    private static PendingIntent installCallback(Context context) {
        Intent intent = new Intent(context, SettingsActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            flags |= PendingIntent.FLAG_MUTABLE;
        }
        return PendingIntent.getActivity(
                context, INSTALL_CALLBACK_REQUEST_CODE, intent, flags);
    }

    private static boolean launchSystemInstaller(Context context, File apk) {
        try {
            Uri uri = FileProvider.getUriForFile(
                    context, context.getPackageName() + ".fileprovider", apk);
            Intent intent = systemInstallerIntent(context, uri);
            if (intent == null) return false;
            context.startActivity(intent);
            return true;
        } catch (Exception exception) {
            Log.w(TAG, "No verified system installer accepted the APK", exception);
            return false;
        }
    }

    public static void schedulePeriodicCheck(Context context) {
        PeriodicWorkRequest request = new PeriodicWorkRequest.Builder(
                AppUpdateWorker.class, 15, TimeUnit.MINUTES)
                .setConstraints(new Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build())
                .build();
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request);
    }

    public static void checkNow(Context context) {
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(AppUpdateWorker.class)
                .setConstraints(new Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build())
                .build();
        WorkManager.getInstance(context).enqueueUniqueWork(
                UNIQUE_WORK_NAME + "_now", ExistingWorkPolicy.REPLACE, request);
    }
}
