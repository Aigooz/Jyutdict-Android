package cc.ecisr.jyutdict.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import org.junit.Test;

public class HttpUtilResponseLimitTest {
    private static InputStream stream(String content) {
        return new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void readsBodiesBelowTheLimit() throws Exception {
        assertEquals("ab", HttpUtil.readBody(stream("ab"), 16));
    }

    @Test
    public void rejectsBodiesAboveTheLimit() {
        IOException failure = assertThrows(IOException.class,
                () -> HttpUtil.readBody(stream("aaaaaaaaaaaaaaaaaaaaaaaaaa"), 8));
        assertEquals(HttpUtil.ResponseTooLargeException.class, failure.getClass());
    }

    @Test
    public void rejectsLongSingleLineBeforeReadingTheWholeBody() {
        CountingRepeatedInputStream input = new CountingRepeatedInputStream(100_000);

        IOException failure = assertThrows(IOException.class,
                () -> HttpUtil.readBody(input, 1024));

        assertEquals(HttpUtil.ResponseTooLargeException.class, failure.getClass());
        assertTrue(input.bytesRead < input.size);
    }

    @Test
    public void rejectsGzipExpansionAboveTheLimit() throws Exception {
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(compressed)) {
            gzip.write("a".repeat(4096).getBytes(StandardCharsets.UTF_8));
        }
        InputStream decoded = new GZIPInputStream(
                new ByteArrayInputStream(compressed.toByteArray()));

        IOException failure = assertThrows(IOException.class,
                () -> HttpUtil.readBody(decoded, 1024));

        assertEquals(HttpUtil.ResponseTooLargeException.class, failure.getClass());
    }

    @Test
    public void redirectPolicyRejectsCrossHostAndNonHttpsTargets() throws Exception {
        URL source = new URL("https://jyutdict.org/api/v1.0/detail");
        assertFalse(HttpUtil.isAllowedRedirect(
                source, new URL("https://example.com/detail")));
        assertFalse(HttpUtil.isAllowedRedirect(
                source, new URL("http://jyutdict.org/detail")));
        assertTrue(HttpUtil.isAllowedRedirect(
                source, new URL("https://jyutdict.org/api/v2/detail")));
    }

    private static final class CountingRepeatedInputStream extends InputStream {
        private final int size;
        private int bytesRead;

        private CountingRepeatedInputStream(int size) {
            this.size = size;
        }

        @Override
        public int read() {
            if (bytesRead >= size) return -1;
            bytesRead++;
            return 'a';
        }

        @Override
        public int read(byte[] buffer, int offset, int length) {
            if (bytesRead >= size) return -1;
            int count = Math.min(length, size - bytesRead);
            java.util.Arrays.fill(buffer, offset, offset + count, (byte) 'a');
            bytesRead += count;
            return count;
        }
    }
}
