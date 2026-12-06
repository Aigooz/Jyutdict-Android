package cc.ecisr.jyutdict.update;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure response and write-bound checks used by the update downloader. */
final class UpdateTransferPolicy {
    private static final Pattern CONTENT_RANGE_PATTERN = Pattern.compile(
            "bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)");

    record ContentRange(long start, long end, long total) {}

    private UpdateTransferPolicy() {}

    static long contentLength(String header) {
        try {
            long length = Long.parseLong(header);
            return length >= 0 ? length : -1;
        } catch (NumberFormatException exception) {
            return -1;
        }
    }

    static ContentRange parseContentRange(String value) {
        if (value == null) return null;
        Matcher matcher = CONTENT_RANGE_PATTERN.matcher(value.trim());
        if (!matcher.matches()) return null;
        try {
            long start = Long.parseLong(matcher.group(1));
            long end = Long.parseLong(matcher.group(2));
            long total = "*".equals(matcher.group(3))
                    ? -1
                    : Long.parseLong(matcher.group(3));
            return new ContentRange(start, end, total);
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    static boolean isUsablePartialRange(ContentRange range,
                                        long existingBytes,
                                        long expectedBytes) {
        return range != null
                && existingBytes >= 0
                && expectedBytes > 0
                && range.start() == existingBytes
                && range.end() >= range.start()
                && range.end() < expectedBytes
                && (range.total() == -1 || range.total() == expectedBytes);
    }

    static boolean canAppend(long downloadedBytes, int nextLength, long expectedBytes) {
        return downloadedBytes >= 0
                && nextLength > 0
                && expectedBytes > 0
                && downloadedBytes <= expectedBytes - nextLength;
    }
}
