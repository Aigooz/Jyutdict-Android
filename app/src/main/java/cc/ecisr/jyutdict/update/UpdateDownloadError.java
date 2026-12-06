package cc.ecisr.jyutdict.update;

/** Classifies update failures by whether the partial artifact is safe to keep. */
final class UpdateDownloadError extends Exception {
    enum Kind {
        CANCELLED,
        TRANSIENT,
        BAD_ARTIFACT,
        RESTART_REQUIRED,
        INVALID_REQUEST,
        TIMEOUT
    }

    private final Kind kind;
    private final boolean retrySameUrl;

    private UpdateDownloadError(Kind kind, String message, boolean retrySameUrl) {
        super(message);
        this.kind = kind;
        this.retrySameUrl = retrySameUrl;
    }

    static UpdateDownloadError cancelled() {
        return new UpdateDownloadError(Kind.CANCELLED, "Download cancelled", false);
    }

    static UpdateDownloadError temporary(String message) {
        return new UpdateDownloadError(Kind.TRANSIENT, message, true);
    }

    static UpdateDownloadError badArtifact(String message) {
        return new UpdateDownloadError(Kind.BAD_ARTIFACT, message, true);
    }

    static UpdateDownloadError restartRequired(String message) {
        return new UpdateDownloadError(Kind.RESTART_REQUIRED, message, true);
    }

    static UpdateDownloadError invalidRequest(String message) {
        return new UpdateDownloadError(Kind.INVALID_REQUEST, message, false);
    }

    static UpdateDownloadError timeout(String message) {
        return new UpdateDownloadError(Kind.TIMEOUT, message, false);
    }

    static UpdateDownloadError fromHttpStatus(int status) {
        if (status == 416) {
            return restartRequired("HTTP 416");
        }
        if (status == 408 || status == 425 || status == 429
                || (status >= 500 && status <= 599)) {
            return temporary("HTTP " + status);
        }
        return invalidRequest("HTTP " + status);
    }

    Kind kind() {
        return kind;
    }

    boolean deletesArtifact() {
        return kind == Kind.BAD_ARTIFACT || kind == Kind.RESTART_REQUIRED;
    }

    boolean retriesSameUrl() {
        return retrySameUrl;
    }

    boolean isCancelled() {
        return kind == Kind.CANCELLED;
    }

    boolean isRetryable() {
        return kind == Kind.TRANSIENT
                || kind == Kind.BAD_ARTIFACT
                || kind == Kind.RESTART_REQUIRED
                || kind == Kind.TIMEOUT;
    }
}
