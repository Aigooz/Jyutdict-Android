package cc.ecisr.jyutdict.update;

/** Bounds WorkManager retries and keeps permanent update failures terminal. */
final class UpdateRetryPolicy {
    static final int MAX_ATTEMPTS = 3;

    private UpdateRetryPolicy() {
    }

    static boolean shouldRetry(UpdateDownloadError.Kind kind, int runAttemptCount) {
        if (kind == null) return false;
        boolean retryable = kind == UpdateDownloadError.Kind.TRANSIENT
                || kind == UpdateDownloadError.Kind.BAD_ARTIFACT
                || kind == UpdateDownloadError.Kind.RESTART_REQUIRED
                || kind == UpdateDownloadError.Kind.TIMEOUT;
        return retryable && Math.max(0, runAttemptCount) + 1 < MAX_ATTEMPTS;
    }
}
