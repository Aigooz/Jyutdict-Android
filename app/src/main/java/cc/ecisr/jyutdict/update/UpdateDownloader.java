package cc.ecisr.jyutdict.update;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import cc.ecisr.jyutdict.R;
import cc.ecisr.jyutdict.utils.LocaleUtil;

public final class UpdateDownloader {
    private static final String TAG = "UpdateDownloader";
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final int DOWNLOAD_ATTEMPTS = 3;
    private static final int BUFFER_SIZE = 65536;
    private static final int PROGRESS_STEP = 65536;
    private static final int MAX_CHECKSUM_BYTES = 65536;
    static final long MAX_APK_BYTES = 256L * 1024 * 1024;
    static final long MAX_TOTAL_TRANSFER_DURATION_MS = TimeUnit.MINUTES.toMillis(10);
    private static final Object ACTIVE_TRANSFER_LOCK = new Object();
    private static TransferControl activeTransfer;

    public enum DownloadState {
        MISSING,
        UNVERIFIED,
        VERIFIED
    }

    public interface Callback {
        void onComplete(boolean success, String message);
    }

    public interface ProgressCallback extends Callback {
        void onProgress(int percent, long downloadedBytes, long totalBytes);

        default void onFailure(UpdateDownloadError.Kind kind, String message) {
            onComplete(false, message);
        }
    }

    public interface DownloadStateCallback {
        void onComplete(DownloadState state);
    }

    public interface DownloadHandle {
        void cancel();
    }

    private enum TransferMode {
        FOREGROUND,
        BACKGROUND,
        CHECK
    }

    private interface DownloadTask {
        void run(TransferControl control) throws Exception;
    }

    private UpdateDownloader() {}

    /**
     * Checks an existing APK off the main thread. Network-backed checksum lookup
     * failures return UNVERIFIED and do not delete the complete artifact.
     */
    public static DownloadHandle checkDownloaded(Context context,
                                                 AppUpdateClient.ReleaseInfo release,
                                                 DownloadStateCallback callback) {
        Context appContext = LocaleUtil.wrap(context.getApplicationContext());
        TransferControl control = new TransferControl(TransferMode.CHECK);
        control.setDeadline(MAX_TOTAL_TRANSFER_DURATION_MS);
        AtomicBoolean finished = new AtomicBoolean();
        Future<?> future = EXECUTOR.submit(() -> {
            DownloadState state = inspectDownloaded(appContext, release, control);
            if (!finished.compareAndSet(false, true)) return;
            MAIN_HANDLER.post(() -> callback.onComplete(state));
        });
        return () -> {
            control.cancel();
            if (finished.compareAndSet(false, true)) {
                future.cancel(true);
            }
        };
    }

    /** Must only be called from a worker or other background thread. */
    public static boolean isDownloaded(Context context,
                                       AppUpdateClient.ReleaseInfo release) {
        TransferControl control = new TransferControl(TransferMode.CHECK);
        control.setDeadline(MAX_TOTAL_TRANSFER_DURATION_MS);
        return inspectDownloaded(
                LocaleUtil.wrap(context.getApplicationContext()), release, control)
                == DownloadState.VERIFIED;
    }

    /** Downloads the APK without launching the installer; for background use. */
    public static DownloadHandle downloadOnly(Context context,
                                              AppUpdateClient.ReleaseInfo release,
                                              ProgressCallback callback) {
        Context localizedContext = LocaleUtil.wrap(context.getApplicationContext());
        return submitDownload(localizedContext, TransferMode.BACKGROUND, callback,
                control -> download(localizedContext, release, callback, control));
    }

    public static DownloadHandle downloadAndInstall(Context context,
                                                    AppUpdateClient.ReleaseInfo release,
                                                    ProgressCallback callback) {
        Context appContext = context.getApplicationContext();
        Context localizedContext = LocaleUtil.wrap(appContext);
        BackgroundUpdateWorker.cancel(context);
        return submitDownload(localizedContext, TransferMode.FOREGROUND, callback, control -> {
            File file = download(localizedContext, release, callback, control);
            control.checkCancelled();
            if (!UpdateManager.installDownloadedUpdate(localizedContext, file)) {
                throw new IllegalStateException("No verified system installer is available");
            }
        });
    }

    private static DownloadHandle submitDownload(Context localizedContext,
                                                 TransferMode mode,
                                                 ProgressCallback callback,
                                                 DownloadTask task) {
        TransferControl control = new TransferControl(mode);
        control.setDeadline(MAX_TOTAL_TRANSFER_DURATION_MS);
        UpdateCallbackGate callbackGate = new UpdateCallbackGate();
        control.setCallbackGate(callbackGate);
        activate(control);
        Future<?> future = EXECUTOR.submit(() -> {
            try {
                task.run(control);
                completeDownload(control, callback, callbackGate,
                        null, null);
            } catch (UpdateDownloadError error) {
                if (!error.isCancelled()) {
                    Log.w(TAG, "Update task failed: " + error.kind(), error);
                }
                completeDownload(control, callback, callbackGate,
                        error.kind(), error.getMessage());
            } catch (Exception exception) {
                Log.e(TAG, "Update task failed", exception);
                String message = exception.getMessage();
                completeDownload(control, callback, callbackGate,
                        control.isCancelled()
                                ? UpdateDownloadError.Kind.CANCELLED
                                : UpdateDownloadError.Kind.INVALID_REQUEST,
                        message == null
                                ? localizedContext.getString(R.string.version_status_failed)
                                : message);
            }
        });
        return () -> {
            control.cancel();
            future.cancel(true);
            completeDownload(control, callback, callbackGate,
                    UpdateDownloadError.Kind.CANCELLED,
                    localizedContext.getString(R.string.version_download_cancelled));
        };
    }

    private static void completeDownload(TransferControl control,
                                         ProgressCallback callback,
                                         UpdateCallbackGate callbackGate,
                                         UpdateDownloadError.Kind failureKind,
                                         String message) {
        if (!callbackGate.finish()) return;
        releaseActive(control);
        MAIN_HANDLER.post(() -> {
            if (failureKind == null) {
                callback.onComplete(true, null);
            } else {
                callback.onFailure(failureKind, message);
            }
        });
    }

    private static DownloadState inspectDownloaded(
            Context context, AppUpdateClient.ReleaseInfo release,
            TransferControl control) {
        if (release == null || !release.hasAsset() || release.assetSize() <= 0) {
            return DownloadState.MISSING;
        }
        File destination = new File(updateDirectory(context), release.assetName());
        if (!destination.isFile()) {
            UpdateSettings.clearVerifiedDigest(context, release);
            return DownloadState.MISSING;
        }
        try {
            validateDownloadedApk(context, release, destination, control);
            return DownloadState.VERIFIED;
        } catch (UpdateDownloadError error) {
            if (error.deletesArtifact()) {
                if (UpdateArtifactFiles.discardForFailure(destination, error)) {
                    UpdateSettings.clearVerifiedDigest(context, release);
                    return DownloadState.MISSING;
                }
            }
            return DownloadState.UNVERIFIED;
        } catch (Exception exception) {
            Log.w(TAG, "Downloaded APK could not be verified", exception);
            return DownloadState.UNVERIFIED;
        }
    }

    public static boolean cancelForegroundDownload() {
        synchronized (ACTIVE_TRANSFER_LOCK) {
            if (activeTransfer == null || activeTransfer.mode != TransferMode.FOREGROUND) {
                return false;
            }
            activeTransfer.cancel();
            activeTransfer = null;
            return true;
        }
    }

    static void cancelActiveForegroundTransfer() {
        cancelForegroundDownload();
    }

    private static File updateDirectory(Context context) {
        File directory = context.getExternalFilesDir("updates");
        if (directory == null) directory = new File(context.getFilesDir(), "updates");
        return directory;
    }

    private static File download(Context context, AppUpdateClient.ReleaseInfo release,
                                 ProgressCallback callback, TransferControl control)
            throws Exception {
        if (release == null || !release.hasAsset() || release.assetSize() <= 0
                || release.assetSize() > MAX_APK_BYTES) {
            throw UpdateDownloadError.invalidRequest("Invalid update size");
        }
        File directory = updateDirectory(context);
        if (!directory.exists() && !directory.mkdirs()) {
            throw new IllegalStateException("Cannot create update directory");
        }
        File destination = new File(directory, release.assetName());
        File canonicalDirectory = directory.getCanonicalFile();
        if (!canonicalDirectory.equals(destination.getCanonicalFile().getParentFile())) {
            throw UpdateDownloadError.invalidRequest("Invalid update asset name");
        }

        if (destination.isFile()) {
            try {
                validateDownloadedApk(context, release, destination, control);
                return destination;
            } catch (UpdateDownloadError error) {
                if (!error.deletesArtifact()) throw error;
                if (!UpdateArtifactFiles.discardForFailure(destination, error)) {
                    throw UpdateDownloadError.temporary(
                            "Cannot remove corrupt update file");
                }
                UpdateSettings.clearVerifiedDigest(context, release);
            }
        }

        File partial = new File(directory, partialName(release));
        if (!canonicalDirectory.equals(partial.getCanonicalFile().getParentFile())) {
            throw UpdateDownloadError.invalidRequest("Invalid partial update path");
        }
        clearOldFiles(directory, partial.getName());
        Set<String> urls = downloadUrls(release);
        if (urls.isEmpty()) {
            throw UpdateDownloadError.invalidRequest("No update download URL");
        }

        UpdateDownloadError lastError = null;
        for (String url : urls) {
            control.checkCancelled();
            if (deadlineExpired(control.deadlineNanos())) {
                throw UpdateDownloadError.timeout("Update transfer timed out");
            }
            try {
                return downloadWithRetry(
                        context, directory, url, release, callback, control);
            } catch (UpdateDownloadError error) {
                if (error.isCancelled() || error.kind() == UpdateDownloadError.Kind.TIMEOUT
                        || error.kind() == UpdateDownloadError.Kind.INVALID_REQUEST) {
                    throw error;
                }
                Log.w(TAG, "Update download failed: " + url, error);
                lastError = error;
            }
        }
        throw lastError == null
                ? UpdateDownloadError.temporary("Download failed")
                : lastError;
    }

    private static File downloadWithRetry(Context context, File directory, String url,
                                          AppUpdateClient.ReleaseInfo release,
                                          ProgressCallback callback, TransferControl control)
            throws Exception {
        UpdateDownloadError lastError = null;
        for (int attempt = 1; attempt <= DOWNLOAD_ATTEMPTS; attempt++) {
            control.checkCancelled();
            if (deadlineExpired(control.deadlineNanos())) {
                throw UpdateDownloadError.timeout("Update transfer timed out");
            }
            try {
                return downloadFrom(
                        context, directory, url, release, callback, control);
            } catch (UpdateDownloadError error) {
                if (error.isCancelled() || error.kind() == UpdateDownloadError.Kind.TIMEOUT
                        || error.kind() == UpdateDownloadError.Kind.INVALID_REQUEST
                        || !error.retriesSameUrl()) {
                    throw error;
                }
                Log.w(TAG, "Update download attempt " + attempt + " failed: " + url,
                        error);
                lastError = error;
            } catch (Exception exception) {
                control.checkCancelled();
                Log.w(TAG, "Update download attempt " + attempt + " failed: " + url,
                        exception);
                lastError = UpdateDownloadError.temporary(exception.getMessage() == null
                        ? "Download failed"
                        : exception.getMessage());
            }
            if (attempt < DOWNLOAD_ATTEMPTS) {
                pauseBeforeRetry(attempt, control);
            }
        }
        throw lastError == null
                ? UpdateDownloadError.temporary("Download failed")
                : lastError;
    }

    private static File downloadFrom(Context context, File directory, String url,
                                     AppUpdateClient.ReleaseInfo release,
                                     ProgressCallback callback, TransferControl control)
            throws Exception {
        File destination = new File(directory, release.assetName());
        File partial = new File(directory, partialName(release));
        long expectedBytes = release.assetSize();
        long existingBytes = partial.isFile() ? partial.length() : 0;
        if (existingBytes > expectedBytes) {
            discard(partial,
                    UpdateDownloadError.badArtifact("Partial APK exceeds update size"));
        }
        if (existingBytes == expectedBytes) {
            return finalizeDownload(context, partial, destination, release, control);
        }
        boolean resuming = existingBytes > 0;

        HttpURLConnection connection = null;
        try {
            connection = UpdateHttp.open(
                    url,
                    "application/octet-stream",
                    false,
                    resuming ? "bytes=" + existingBytes + "-" : null,
                    8000,
                    30000);
            control.attach(connection);
            control.checkCancelled();
            int status = connection.getResponseCode();
            if (status == 416) {
                discard(partial, UpdateDownloadError.fromHttpStatus(status));
            }
            if (status == HttpURLConnection.HTTP_PARTIAL) {
                UpdateTransferPolicy.ContentRange range =
                        UpdateTransferPolicy.parseContentRange(
                        connection.getHeaderField("Content-Range"));
                if (!UpdateTransferPolicy.isUsablePartialRange(
                        range, existingBytes, expectedBytes)) {
                    discard(partial, UpdateDownloadError.restartRequired(
                            "Invalid partial content range"));
                }
                if (range.total() > 0 && range.total() != expectedBytes) {
                    discard(partial, UpdateDownloadError.badArtifact(
                            "Partial response has the wrong total size"));
                }
            } else if (status != HttpURLConnection.HTTP_OK) {
                throw UpdateDownloadError.fromHttpStatus(status);
            } else {
                if (resuming) {
                    discard(partial, UpdateDownloadError.restartRequired(
                            "Server ignored the resume range"));
                }
                long responseLength =
                        contentLength(connection.getHeaderField("Content-Length"));
                if (responseLength > MAX_APK_BYTES
                        || (responseLength >= 0 && responseLength != expectedBytes)) {
                    discard(partial, UpdateDownloadError.badArtifact(
                            "Update response has the wrong size"));
                }
            }

            long downloadedBytes = existingBytes;
            postProgress(callback, control, downloadedBytes, expectedBytes);
            try (InputStream input = connection.getInputStream();
                 FileOutputStream fileOutput =
                         new FileOutputStream(partial, resuming);
                 OutputStream output = new BufferedOutputStream(fileOutput, BUFFER_SIZE)) {
                byte[] buffer = new byte[BUFFER_SIZE];
                long lastProgressAt = downloadedBytes;
                int length;
                while ((length = input.read(buffer)) != -1) {
                    control.checkCancelled();
                    if (deadlineExpired(control.deadlineNanos())) {
                        throw UpdateDownloadError.timeout("Update transfer timed out");
                    }
                    if (!UpdateTransferPolicy.canAppend(
                            downloadedBytes, length, expectedBytes)) {
                        discard(partial, UpdateDownloadError.badArtifact(
                                "Update response exceeded the declared size"));
                    }
                    output.write(buffer, 0, length);
                    downloadedBytes += length;
                    if (downloadedBytes - lastProgressAt >= PROGRESS_STEP) {
                        lastProgressAt = downloadedBytes;
                        postProgress(callback, control, downloadedBytes, expectedBytes);
                    }
                }
                output.flush();
                fileOutput.getFD().sync();
            } catch (UpdateDownloadError error) {
                throw error;
            } catch (IOException exception) {
                control.checkCancelled();
                throw UpdateDownloadError.temporary(exception.getMessage() == null
                        ? "Network transfer failed"
                        : exception.getMessage());
            }
            postProgress(callback, control, downloadedBytes, expectedBytes);
            if (downloadedBytes != expectedBytes) {
                throw UpdateDownloadError.temporary("Incomplete download: "
                        + downloadedBytes + "/" + expectedBytes);
            }
            return finalizeDownload(context, partial, destination, release, control);
        } finally {
            if (connection != null) control.detach(connection);
            if (connection != null) connection.disconnect();
        }
    }

    private static File finalizeDownload(Context context, File partial, File destination,
                                         AppUpdateClient.ReleaseInfo release,
                                         TransferControl control)
            throws Exception {
        try {
            validateDownloadedApk(context, release, partial, control);
        } catch (UpdateDownloadError error) {
            if (error.deletesArtifact()) {
                if (!UpdateArtifactFiles.discardForFailure(partial, error)) {
                    throw UpdateDownloadError.temporary(
                            "Cannot remove corrupt update file");
                }
                UpdateSettings.clearVerifiedDigest(context, release);
            }
            throw error;
        }
        if (destination.exists() && !destination.delete()) {
            throw UpdateDownloadError.temporary("Cannot replace the downloaded APK");
        }
        if (!partial.renameTo(destination)) {
            throw UpdateDownloadError.temporary("Cannot finalize update file");
        }
        return destination;
    }

    private static void validateDownloadedApk(
            Context context, AppUpdateClient.ReleaseInfo release, File apk,
            TransferControl control) throws Exception {
        long releaseSize = release.assetSize();
        if (releaseSize <= 0 || releaseSize > MAX_APK_BYTES
                || apk.length() != releaseSize) {
            throw UpdateDownloadError.badArtifact("APK length mismatch");
        }
        control.checkCancelled();
        if (deadlineExpired(control.deadlineNanos())) {
            throw UpdateDownloadError.timeout("Update transfer timed out");
        }

        String expectedDigest = UpdateSettings.getVerifiedDigest(context, release);
        if (expectedDigest == null || expectedDigest.isEmpty()) {
            expectedDigest = fetchChecksumDigest(context, release, control);
        }
        String actualDigest = UpdateIntegrity.sha256(apk);
        if (!MessageDigest.isEqual(
                expectedDigest.getBytes(StandardCharsets.US_ASCII),
                actualDigest.getBytes(StandardCharsets.US_ASCII))) {
            throw UpdateDownloadError.badArtifact(
                    context.getString(R.string.version_checksum_failed));
        }
        control.checkCancelled();
        if (deadlineExpired(control.deadlineNanos())) {
            throw UpdateDownloadError.timeout("Update transfer timed out");
        }

        PackageManager manager = context.getPackageManager();
        int flags = packageSignatureFlags();
        PackageInfo archive = manager.getPackageArchiveInfo(apk.getAbsolutePath(), flags);
        PackageInfo installed = manager.getPackageInfo(context.getPackageName(), flags);
        if (archive == null || !context.getPackageName().equals(archive.packageName)
                || !isNotDowngrade(archive.versionCode, installed.versionCode)) {
            throw UpdateDownloadError.badArtifact(
                    context.getString(R.string.version_package_invalid));
        }
        if (!sameSigner(archive, installed)) {
            throw UpdateDownloadError.badArtifact(
                    context.getString(R.string.version_package_invalid));
        }
        UpdateSettings.setVerifiedDigest(context, release, actualDigest);
    }

    private static String fetchChecksumDigest(
            Context context, AppUpdateClient.ReleaseInfo release,
            TransferControl control)
            throws Exception {
        long deadlineNanos = control.deadlineNanos();
        if (release.checksumSize() > MAX_CHECKSUM_BYTES) {
            throw UpdateDownloadError.temporary("Checksum manifest is too large");
        }
        Set<String> urls = checksumUrls(release);
        if (urls.isEmpty()) {
            throw UpdateDownloadError.temporary(
                    context.getString(R.string.version_checksum_missing));
        }
        UpdateDownloadError lastError = null;
        for (String url : urls) {
            HttpURLConnection connection = null;
            try {
                control.checkCancelled();
                connection = UpdateHttp.open(url, "text/plain", false,
                        null, 8000, 20000);
                control.attach(connection);
                control.checkCancelled();
                int status = connection.getResponseCode();
                if (status != HttpURLConnection.HTTP_OK) {
                    throw UpdateDownloadError.temporary("Checksum HTTP " + status);
                }
                long responseLength =
                        contentLength(connection.getHeaderField("Content-Length"));
                if (responseLength < 0) {
                    responseLength = release.checksumSize();
                }
                if (responseLength > MAX_CHECKSUM_BYTES) {
                    throw UpdateDownloadError.temporary("Checksum manifest is too large");
                }
                String manifest = UpdateIntegrity.readLimitedUtf8(
                        connection.getInputStream(), MAX_CHECKSUM_BYTES);
                String digest = UpdateIntegrity.digestForAsset(manifest, release.assetName());
                if (digest == null) {
                    throw UpdateDownloadError.temporary(
                            "Checksum entry is missing for " + release.assetName());
                }
                return digest;
            } catch (UpdateDownloadError error) {
                lastError = error;
            } catch (Exception exception) {
                control.checkCancelled();
                if (deadlineExpired(deadlineNanos)) {
                    throw UpdateDownloadError.timeout("Update transfer timed out");
                }
                lastError = UpdateDownloadError.temporary(exception.getMessage() == null
                        ? "Checksum manifest is unavailable"
                        : exception.getMessage());
            } finally {
                if (connection != null) control.detach(connection);
                if (connection != null) connection.disconnect();
            }
        }
        throw lastError == null
                ? UpdateDownloadError.temporary("Checksum manifest is unavailable")
                : lastError;
    }

    private static Set<String> downloadUrls(AppUpdateClient.ReleaseInfo release) {
        Set<String> urls = new LinkedHashSet<>();
        addIfPresent(urls, release.assetDownloadUrl());
        addIfPresent(urls, release.assetApiUrl());
        return urls;
    }

    private static Set<String> checksumUrls(AppUpdateClient.ReleaseInfo release) {
        Set<String> urls = new LinkedHashSet<>();
        addIfPresent(urls, release.checksumDownloadUrl());
        addIfPresent(urls, release.checksumApiUrl());
        return urls;
    }

    private static void addIfPresent(Set<String> urls, String url) {
        if (url != null && !url.isEmpty()) urls.add(url);
    }

    private static void pauseBeforeRetry(int attempt, TransferControl control)
            throws UpdateDownloadError {
        long deadline = control.deadlineNanos();
        long remainingMs =
                TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
        long pauseMs = attempt * 1200L;
        if (remainingMs <= 0) {
            throw UpdateDownloadError.timeout("Update transfer timed out");
        }
        try {
            long waitUntil = System.nanoTime()
                    + TimeUnit.MILLISECONDS.toNanos(Math.min(pauseMs, remainingMs));
            while (!control.isCancelled() && System.nanoTime() < waitUntil) {
                long remaining = TimeUnit.NANOSECONDS.toMillis(
                        waitUntil - System.nanoTime());
                if (remaining <= 0) break;
                Thread.sleep(Math.min(remaining, 100));
            }
            control.checkCancelled();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw UpdateDownloadError.cancelled();
        }
    }

    private static void discard(File artifact, UpdateDownloadError error)
            throws UpdateDownloadError {
        if (error.deletesArtifact()
                && !UpdateArtifactFiles.discardForFailure(artifact, error)) {
            throw UpdateDownloadError.temporary("Cannot remove corrupt update file");
        }
        throw error;
    }

    private static boolean deadlineExpired(long deadline) {
        return deadline - System.nanoTime() <= 0;
    }

    private static boolean sameSigner(PackageInfo archive, PackageInfo installed)
            throws Exception {
        byte[] archiveDigest = signerDigest(archive);
        byte[] installedDigest = signerDigest(installed);
        return archiveDigest != null && installedDigest != null
                && MessageDigest.isEqual(archiveDigest, installedDigest);
    }

    private static byte[] signerDigest(PackageInfo info) throws Exception {
        Signature[] signatures = packageSignatures(info);
        if (signatures.length == 0) return null;
        return MessageDigest.getInstance("SHA-256").digest(signatures[0].toByteArray());
    }

    private static int packageSignatureFlags() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                ? PackageManager.GET_SIGNING_CERTIFICATES
                : PackageManager.GET_SIGNATURES;
    }

    @SuppressWarnings("deprecation")
    static Signature[] packageSignatures(PackageInfo info) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            if (info.signingInfo == null) return new Signature[0];
            Signature[] signatures = info.signingInfo.getApkContentsSigners();
            return signatures == null ? new Signature[0] : signatures;
        }
        return info.signatures == null ? new Signature[0] : info.signatures;
    }

    static long contentLength(String header) {
        return UpdateTransferPolicy.contentLength(header);
    }

    static boolean isNotDowngrade(int candidateVersionCode, int installedVersionCode) {
        return candidateVersionCode >= installedVersionCode;
    }

    private static String partialName(AppUpdateClient.ReleaseInfo release) {
        String name = release.tagName() + "-" + release.assetName() + ".part";
        return name.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static void postProgress(ProgressCallback callback, TransferControl control,
                                     long downloadedBytes, long totalBytes) {
        int percent = totalBytes > 0
                ? (int) Math.min(100, downloadedBytes * 100 / totalBytes)
                : -1;
        MAIN_HANDLER.post(() -> {
            if (control.canPostProgress()) {
                callback.onProgress(percent, downloadedBytes, totalBytes);
            }
        });
    }

    private static void activate(TransferControl control) {
        synchronized (ACTIVE_TRANSFER_LOCK) {
            if (activeTransfer != null) activeTransfer.cancel();
            activeTransfer = control;
        }
    }

    private static void releaseActive(TransferControl control) {
        synchronized (ACTIVE_TRANSFER_LOCK) {
            if (activeTransfer == control) activeTransfer = null;
        }
    }

    private static void clearOldFiles(File directory, String keepName) {
        File[] files = directory.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (file.isFile() && !keepName.equals(file.getName())) file.delete();
        }
    }

    private static final class TransferControl {
        private final TransferMode mode;
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private volatile long deadlineNanos;
        private HttpURLConnection connection;
        private UpdateCallbackGate callbackGate;

        private TransferControl(TransferMode mode) {
            this.mode = mode;
        }

        void setDeadline(long durationMs) {
            deadlineNanos = System.nanoTime()
                    + TimeUnit.MILLISECONDS.toNanos(durationMs);
        }

        long deadlineNanos() {
            return deadlineNanos;
        }

        void setCallbackGate(UpdateCallbackGate callbackGate) {
            this.callbackGate = callbackGate;
        }

        boolean canPostProgress() {
            return !isCancelled()
                    && (callbackGate == null || callbackGate.tryProgress());
        }

        boolean isCancelled() {
            return cancelled.get() || Thread.currentThread().isInterrupted();
        }

        void checkCancelled() throws UpdateDownloadError {
            if (isCancelled()) throw UpdateDownloadError.cancelled();
        }

        synchronized void attach(HttpURLConnection connection) {
            if (cancelled.get()) {
                connection.disconnect();
                return;
            }
            this.connection = connection;
        }

        synchronized void detach(HttpURLConnection connection) {
            if (this.connection == connection) this.connection = null;
        }

        void cancel() {
            cancelled.set(true);
            HttpURLConnection active;
            synchronized (this) {
                active = connection;
                connection = null;
            }
            if (active != null) active.disconnect();
        }
    }
}
