package cc.ecisr.jyutdict.update;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.work.Constraints;
import androidx.work.Data;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Downloads an update after the user explicitly chooses background mode. */
public final class BackgroundUpdateWorker extends Worker {
    private static final String TAG = "BackgroundUpdateWorker";
    static final String UNIQUE_WORK_NAME = "jyutdict_background_update_download";
    private static final String KEY_GENERATION = "generation";
    private static final String KEY_TAG_NAME = "tag_name";
    private static final String KEY_VERSION_NAME = "version_name";
    private static final String KEY_BUILD_NUMBER = "build_number";
    private static final String KEY_ASSET_NAME = "asset_name";
    private static final String KEY_ASSET_API_URL = "asset_api_url";
    private static final String KEY_ASSET_DOWNLOAD_URL = "asset_download_url";
    private static final String KEY_ASSET_SIZE = "asset_size";
    private static final String KEY_CHECKSUM_API_URL = "checksum_api_url";
    private static final String KEY_CHECKSUM_DOWNLOAD_URL = "checksum_download_url";
    private static final String KEY_CHECKSUM_SIZE = "checksum_size";

    private final UpdateJobGate jobGate = new UpdateJobGate();
    private final CountDownLatch completion = new CountDownLatch(1);
    private final AtomicBoolean downloadSucceeded = new AtomicBoolean();
    private volatile UpdateDownloader.DownloadHandle downloadHandle;
    private volatile UpdateDownloadError.Kind failureKind;
    private long generation;

    public BackgroundUpdateWorker(@NonNull Context context,
                                  @NonNull WorkerParameters params) {
        super(context, params);
    }

    public static void enqueue(Context context, AppUpdateClient.ReleaseInfo release) {
        UpdateDownloader.cancelForegroundDownload();
        long generation = UpdateSettings.nextBackgroundGeneration(context);
        Data input = new Data.Builder()
                .putLong(KEY_GENERATION, generation)
                .putString(KEY_TAG_NAME, release.tagName())
                .putString(KEY_VERSION_NAME, release.versionName())
                .putInt(KEY_BUILD_NUMBER, release.buildNumber())
                .putString(KEY_ASSET_NAME, release.assetName())
                .putString(KEY_ASSET_API_URL, release.assetApiUrl())
                .putString(KEY_ASSET_DOWNLOAD_URL, release.assetDownloadUrl())
                .putLong(KEY_ASSET_SIZE, release.assetSize())
                .putString(KEY_CHECKSUM_API_URL, release.checksumApiUrl())
                .putString(KEY_CHECKSUM_DOWNLOAD_URL, release.checksumDownloadUrl())
                .putLong(KEY_CHECKSUM_SIZE, release.checksumSize())
                .build();
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(BackgroundUpdateWorker.class)
                .setConstraints(new Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build())
                .setInputData(input)
                .build();
        WorkManager.getInstance(context.getApplicationContext()).enqueueUniqueWork(
                UNIQUE_WORK_NAME, ExistingWorkPolicy.REPLACE, request);
    }

    public static void cancel(Context context) {
        Context appContext = context.getApplicationContext();
        UpdateSettings.invalidateBackgroundGeneration(appContext);
        WorkManager.getInstance(appContext).cancelUniqueWork(UNIQUE_WORK_NAME);
        UpdateNotifier.cancelDownloadProgress(appContext);
    }

    @NonNull
    @Override
    public Result doWork() {
        generation = getInputData().getLong(KEY_GENERATION, 0L);
        if (!isCurrentGeneration()) {
            jobGate.cancel();
            return Result.success();
        }
        AppUpdateClient.ReleaseInfo release = releaseFromInput();
        if (release == null || !release.hasAsset()
                || release.assetSize() <= 0
                || release.assetSize() > UpdateDownloader.MAX_APK_BYTES) {
            jobGate.complete();
            return Result.failure();
        }

        Context context = getApplicationContext();
        try {
            if (UpdateDownloader.isDownloaded(context, release)) {
                if (jobGate.complete() && isCurrentGeneration()) {
                    UpdateNotifier.notifyInstallReady(context, release, generation);
                }
                return Result.success();
            }
        } catch (Exception exception) {
            Log.w(TAG, "Existing update could not be checked", exception);
            failureKind = UpdateDownloadError.Kind.TRANSIENT;
            return retryOrFail();
        }

        downloadHandle = UpdateDownloader.downloadOnly(
                context, release, new UpdateDownloader.ProgressCallback() {
            @Override
            public void onProgress(int percent, long downloadedBytes, long totalBytes) {
                if (!jobGate.isActive() || !isCurrentGeneration()) return;
                UpdateNotifier.notifyDownloadProgress(
                        context, release, generation,
                        percent, downloadedBytes, totalBytes);
            }

            @Override
            public void onComplete(boolean downloadSuccess, String message) {
                if (!jobGate.complete()) return;
                downloadSucceeded.set(downloadSuccess);
                completion.countDown();
                if (!isCurrentGeneration()) return;
                if (downloadSuccess) {
                    UpdateNotifier.notifyInstallReady(context, release, generation);
                } else {
                    UpdateNotifier.notifyDownloadFailed(context, generation, message);
                }
            }

            @Override
            public void onFailure(UpdateDownloadError.Kind kind, String message) {
                failureKind = kind;
                onComplete(false, message);
            }
        });
        UpdateDownloader.DownloadHandle handle = downloadHandle;
        jobGate.setCancelAction(() -> {
            if (handle != null) handle.cancel();
        });
        if (!jobGate.isActive()) return Result.success();

        try {
            if (!completion.await(10, TimeUnit.MINUTES)) {
                failureKind = UpdateDownloadError.Kind.TIMEOUT;
                jobGate.cancel();
                UpdateNotifier.cancelDownloadProgress(context, generation);
                Log.w(TAG, "Background update download timed out");
                return retryOrFail();
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            failureKind = UpdateDownloadError.Kind.TRANSIENT;
            jobGate.cancel();
            UpdateNotifier.cancelDownloadProgress(context, generation);
            return retryOrFail();
        }
        if (downloadSucceeded.get()) return Result.success();
        if (!isCurrentGeneration()) return Result.success();
        return retryOrFail();
    }

    private Result retryOrFail() {
        if (UpdateRetryPolicy.shouldRetry(failureKind, getRunAttemptCount())) {
            return Result.retry();
        }
        return Result.failure();
    }

    private boolean isCurrentGeneration() {
        return UpdateSettings.isCurrentBackgroundGeneration(
                getApplicationContext(), generation);
    }

    @Override
    public void onStopped() {
        boolean wasActive = jobGate.cancel();
        completion.countDown();
        if (wasActive) {
            UpdateNotifier.cancelDownloadProgress(getApplicationContext(), generation);
        }
        super.onStopped();
    }

    private AppUpdateClient.ReleaseInfo releaseFromInput() {
        Data input = getInputData();
        String tagName = input.getString(KEY_TAG_NAME);
        String versionName = input.getString(KEY_VERSION_NAME);
        String assetName = input.getString(KEY_ASSET_NAME);
        if (tagName == null || versionName == null || assetName == null) return null;
        return new AppUpdateClient.ReleaseInfo(
                tagName,
                versionName,
                input.getInt(KEY_BUILD_NUMBER, 0),
                assetName,
                input.getString(KEY_ASSET_API_URL),
                input.getString(KEY_ASSET_DOWNLOAD_URL),
                input.getLong(KEY_ASSET_SIZE, 0),
                input.getString(KEY_CHECKSUM_API_URL),
                input.getString(KEY_CHECKSUM_DOWNLOAD_URL),
                input.getLong(KEY_CHECKSUM_SIZE, 0),
                ""
        );
    }
}
