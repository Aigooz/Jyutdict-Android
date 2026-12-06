package cc.ecisr.jyutdict.update;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

public class UpdateWorkflowContractTest {
    private static final String SETUP_JAVA_SHA =
            "c5195efecf7bdfc987ee8bae7a71cb8b11521c00";

    @Test
    public void workflowsUsePinnedJavaActionAndReleaseSecrets() throws Exception {
        Path root = repositoryRoot();
        String publicWorkflow = Files.readString(
                root.resolve(".github/workflows/public-update.yml"),
                StandardCharsets.UTF_8);
        String pullRequestWorkflow = Files.readString(
                root.resolve(".github/workflows/pr-checks.yml"),
                StandardCharsets.UTF_8);

        assertTrue(publicWorkflow.contains("actions/setup-java@" + SETUP_JAVA_SHA));
        assertTrue(pullRequestWorkflow.contains("actions/setup-java@" + SETUP_JAVA_SHA));
        for (String required : new String[]{
                "ANDROID_RELEASE_KEYSTORE_B64",
                "ANDROID_RELEASE_STORE_PASSWORD",
                "ANDROID_RELEASE_KEY_ALIAS",
                "ANDROID_RELEASE_KEY_PASSWORD",
                "ANDROID_SIGNING_CERT_SHA256"}) {
            assertTrue(required, publicWorkflow.contains(required));
        }
        assertFalse(publicWorkflow.contains("ANDROID_DEBUG_KEYSTORE_B64"));
        assertFalse(publicWorkflow.contains("androiddebugkey"));
        assertTrue(publicWorkflow.contains("targetCommitish"));
        assertTrue(publicWorkflow.contains("verify-release-apk.sh"));
        assertTrue(publicWorkflow.contains(
                "V[0-9]+ Signer: certificate SHA-256 digest:"));
        assertTrue(publicWorkflow.contains("signer_fingerprints"));
    }

    @Test
    public void newDraftCanBeCreatedWithoutAssetsBeforeUpload() throws Exception {
        String publicWorkflow = Files.readString(
                repositoryRoot().resolve(".github/workflows/public-update.yml"),
                StandardCharsets.UTF_8);

        int createDraft = publicWorkflow.indexOf("gh release create");
        int viewCreatedDraft = publicWorkflow.indexOf("gh release view", createDraft);
        int uploadAssets = publicWorkflow.indexOf("gh release upload", viewCreatedDraft);
        int requireAssetsAfterCreate =
                publicWorkflow.indexOf("require_release_assets", viewCreatedDraft);

        assertTrue(createDraft >= 0);
        assertTrue(viewCreatedDraft > createDraft);
        assertTrue(uploadAssets > viewCreatedDraft);
        assertTrue(requireAssetsAfterCreate > uploadAssets);
        assertTrue(publicWorkflow.substring(viewCreatedDraft, uploadAssets)
                .contains("require_release_target"));
    }

    private Path repositoryRoot() {
        Path current = Paths.get(System.getProperty("user.dir")).toAbsolutePath();
        while (current != null) {
            if (Files.isDirectory(current.resolve(".github/workflows"))) return current;
            current = current.getParent();
        }
        throw new AssertionError("Repository root not found");
    }
}
