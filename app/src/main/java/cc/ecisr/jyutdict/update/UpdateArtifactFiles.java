package cc.ecisr.jyutdict.update;

import java.io.File;

/** Applies artifact-retention decisions without depending on Android. */
final class UpdateArtifactFiles {
    private UpdateArtifactFiles() {}

    static boolean discardForFailure(File artifact, UpdateDownloadError error) {
        if (artifact == null || error == null || !error.deletesArtifact()) {
            return false;
        }
        return artifact.delete() || !artifact.exists();
    }
}
