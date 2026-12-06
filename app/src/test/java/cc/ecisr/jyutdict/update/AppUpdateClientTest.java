package cc.ecisr.jyutdict.update;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

public class AppUpdateClientTest {
    @Test
    public void parsesBuildTags() {
        assertEquals(42, AppUpdateClient.parseBuildNumber("build-42"));
        assertEquals(42, AppUpdateClient.parseBuildNumber("release-build-42"));
        assertEquals(0, AppUpdateClient.parseBuildNumber("build-0"));
        assertEquals(0, AppUpdateClient.parseBuildNumber("build-not-a-number"));
    }

    @Test
    public void parsesSemanticTagsWithComparableVersionCode() {
        assertEquals(80201, AppUpdateClient.parseBuildNumber("v8.2.1"));
        assertEquals(80201, AppUpdateClient.parseBuildNumber("8.2.1-beta"));
        assertEquals(0, AppUpdateClient.parseBuildNumber("v0.100.1"));
        assertEquals(0, AppUpdateClient.parseBuildNumber("v0.8"));
    }

    @Test
    public void releaseBodyIsBoundedByBytesAndDeadline() throws Exception {
        byte[] body = "{\"releases\":[]}".getBytes(StandardCharsets.UTF_8);
        assertEquals("{\"releases\":[]}",
                AppUpdateClient.readBody(new ByteArrayInputStream(body),
                        System.nanoTime() + 1_000_000_000L));
        byte[] tooLarge = new byte[4_000_001];
        assertThrows(java.io.IOException.class, () ->
                AppUpdateClient.readBody(new ByteArrayInputStream(tooLarge),
                        System.nanoTime() + 1_000_000_000L));
        assertThrows(java.io.IOException.class, () ->
                AppUpdateClient.readBody(new ByteArrayInputStream(body),
                        System.nanoTime() - 1L));
    }

}
