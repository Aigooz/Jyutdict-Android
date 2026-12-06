package cc.ecisr.jyutdict.network;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPOutputStream;

public class ApiClientResponseLimitTest {
    @Test
    public void rejectsGzipExpansionAboveTheLimit() throws Exception {
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(compressed)) {
            gzip.write("a".repeat(4096).getBytes(StandardCharsets.UTF_8));
        }
        IOException failure = assertThrows(IOException.class,
                () -> ApiClient.readBody(
                        new ByteArrayInputStream(compressed.toByteArray()), "gzip", 1024));

        assertEquals(IOException.class, failure.getClass());
    }

    @Test
    public void readsPlainJsonWithoutRewritingIt() throws Exception {
        assertEquals("{\"ok\":true}", ApiClient.readBody(
                new ByteArrayInputStream("{\"ok\":true}".getBytes(StandardCharsets.UTF_8)),
                null,
                64
        ));
    }

    @Test
    public void redirectPolicyRejectsCrossHostTargets() throws Exception {
        URL source = new URL("https://jyutdict.org/api/v1.0/detail");
        assertFalse(ApiClient.isAllowedRedirect(
                source, new URL("https://example.com/detail")));
        assertTrue(ApiClient.isAllowedRedirect(
                source, new URL("https://jyutdict.org/api/v2/detail")));
    }
}
