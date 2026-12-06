package cc.ecisr.jyutdict.update;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

public class UpdateDownloadPolicyTest {
    @Test
    public void acceptsOnlyTrustedHttpsUpdateHosts() throws Exception {
        assertNotNull(UpdateUrlPolicy.requireTrusted(
                "https://github.com/Aigooz/Jyutdict-Android/releases/download/x/app.apk"));
        assertNotNull(UpdateUrlPolicy.requireTrusted(
                "https://api.github.com/assets/123"));
        assertNotNull(UpdateUrlPolicy.requireTrusted(
                "https://release-assets.githubusercontent.com/github-production-release-asset-x"));
        assertNotNull(UpdateUrlPolicy.requireTrusted(
                "https://github-production-release-asset-2e65be.s3.amazonaws.com/object"));

        assertThrows(IOException.class, () -> UpdateUrlPolicy.requireTrusted(
                "http://github.com/app.apk"));
        assertThrows(IOException.class, () -> UpdateUrlPolicy.requireTrusted(
                "https://github.com.evil.example/app.apk"));
        assertThrows(IOException.class, () -> UpdateUrlPolicy.requireTrusted(
                "https://github.com@evil.example/app.apk"));
        assertThrows(IOException.class, () -> UpdateUrlPolicy.requireTrusted(
                "https://github.com:444/app.apk"));
        assertThrows(IOException.class, () -> UpdateUrlPolicy.requireTrusted(
                "https://github-production-release-asset-evil.s3.amazonaws.com/app.apk"));
    }

    @Test
    public void validatesEachRedirectHop() throws Exception {
        URL current = UpdateUrlPolicy.requireTrusted("https://github.com/releases/app");
        assertEquals("https://release-assets.githubusercontent.com/object",
                UpdateUrlPolicy.resolveRedirect(
                        current, "https://release-assets.githubusercontent.com/object")
                        .toExternalForm());
        assertEquals("https://github.com/assets/app",
                UpdateUrlPolicy.resolveRedirect(current, "/assets/app").toExternalForm());
        assertThrows(IOException.class, () -> UpdateUrlPolicy.resolveRedirect(
                current, "https://evil.example/object"));
        assertThrows(IOException.class, () -> UpdateUrlPolicy.resolveRedirect(
                current, "http://release-assets.githubusercontent.com/object"));
    }

    @Test
    public void classifiesRetryableAndCorruptFailures() {
        UpdateDownloadError network = UpdateDownloadError.fromHttpStatus(503);
        assertEquals(UpdateDownloadError.Kind.TRANSIENT, network.kind());
        assertFalse(network.deletesArtifact());

        UpdateDownloadError badPart =
                UpdateDownloadError.badArtifact("checksum mismatch");
        assertEquals(UpdateDownloadError.Kind.BAD_ARTIFACT, badPart.kind());
        assertTrue(badPart.deletesArtifact());
        assertTrue(badPart.retriesSameUrl());

        UpdateDownloadError range = UpdateDownloadError.fromHttpStatus(416);
        assertEquals(UpdateDownloadError.Kind.RESTART_REQUIRED, range.kind());
        assertTrue(range.deletesArtifact());
    }

    @Test
    public void removesBadPartButKeepsCompleteArtifactOnTemporaryFailure()
            throws Exception {
        File badPart = tempFile("bad-update-part");
        File complete = tempFile("complete-update");
        try {
            assertTrue(UpdateArtifactFiles.discardForFailure(
                    badPart, UpdateDownloadError.badArtifact("digest mismatch")));
            assertFalse(badPart.exists());
            assertFalse(UpdateArtifactFiles.discardForFailure(
                    complete, UpdateDownloadError.temporary("checksum HTTP 503")));
            assertTrue(complete.exists());
        } finally {
            badPart.delete();
            complete.delete();
        }
    }

    @Test
    public void stopsWritingAtDeclaredAssetSize() {
        assertTrue(UpdateDownloader.MAX_APK_BYTES > 0);
        assertTrue(UpdateTransferPolicy.canAppend(4, 6, 10));
        assertFalse(UpdateTransferPolicy.canAppend(5, 6, 10));
        assertFalse(UpdateTransferPolicy.canAppend(0, 1, 0));
        assertFalse(UpdateTransferPolicy.canAppend(-1, 1, 10));
        assertFalse(UpdateTransferPolicy.canAppend(0, 0, 10));
    }

    @Test
    public void validates206RangesAnd416Restart() {
        UpdateTransferPolicy.ContentRange range =
                UpdateTransferPolicy.parseContentRange("bytes 4-9/10");
        assertNotNull(range);
        assertTrue(UpdateTransferPolicy.isUsablePartialRange(range, 4, 10));
        assertFalse(UpdateTransferPolicy.isUsablePartialRange(range, 3, 10));
        assertFalse(UpdateTransferPolicy.isUsablePartialRange(
                UpdateTransferPolicy.parseContentRange("bytes 4-9/11"), 4, 10));
        assertEquals(UpdateDownloadError.Kind.RESTART_REQUIRED,
                UpdateDownloadError.fromHttpStatus(416).kind());
    }

    @Test
    public void cancellingJobRunsHandleOnceAndBlocksCompletion() {
        UpdateJobGate gate = new UpdateJobGate();
        AtomicInteger cancellations = new AtomicInteger();
        gate.setCancelAction(cancellations::incrementAndGet);

        assertTrue(gate.isActive());
        assertTrue(gate.cancel());
        assertFalse(gate.cancel());
        assertFalse(gate.complete());
        assertFalse(gate.isActive());
        assertEquals(1, cancellations.get());

        UpdateJobGate lateHandle = new UpdateJobGate();
        assertTrue(lateHandle.cancel());
        lateHandle.setCancelAction(cancellations::incrementAndGet);
        assertEquals(2, cancellations.get());
    }

    @Test
    public void terminalCallbackBlocksLaterProgress() {
        UpdateCallbackGate gate = new UpdateCallbackGate();
        assertTrue(gate.tryProgress());
        assertTrue(gate.finish());
        assertFalse(gate.tryProgress());
        assertFalse(gate.finish());
    }

    @Test
    public void retriesTransientFailuresOnlyWithinTheAttemptBudget() {
        assertTrue(UpdateRetryPolicy.shouldRetry(
                UpdateDownloadError.Kind.TRANSIENT, 0));
        assertTrue(UpdateRetryPolicy.shouldRetry(
                UpdateDownloadError.Kind.TIMEOUT, 1));
        assertFalse(UpdateRetryPolicy.shouldRetry(
                UpdateDownloadError.Kind.TRANSIENT, 2));
        assertFalse(UpdateRetryPolicy.shouldRetry(
                UpdateDownloadError.Kind.INVALID_REQUEST, 0));
        assertFalse(UpdateRetryPolicy.shouldRetry(
                UpdateDownloadError.Kind.CANCELLED, 0));
    }

    private File tempFile(String prefix) throws Exception {
        File file = File.createTempFile(prefix, ".bin");
        try (FileOutputStream output = new FileOutputStream(file)) {
            output.write("update".getBytes(StandardCharsets.UTF_8));
        }
        return file;
    }
}
