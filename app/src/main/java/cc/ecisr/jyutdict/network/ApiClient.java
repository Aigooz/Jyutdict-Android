package cc.ecisr.jyutdict.network;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.GZIPInputStream;

/** JSON API client for public Jyutdict requests. */
public final class ApiClient {
    public static final String BASE_URL = "https://jyutdict.org";
    /** Characters buffered from one response; JSON payloads stay far below this. */
    private static final int MAX_RESPONSE_CHARS = 4_000_000;
    private static final int MAX_RESPONSE_BYTES = MAX_RESPONSE_CHARS * 4;
    private static final int MAX_HEADER_FIELDS = 100;
    private static final int MAX_HEADER_CHARS = 64 * 1024;
    private static final int MAX_REDIRECTS = 5;
    private static final int READ_BUFFER_CHARS = 8 * 1024;
    private static final Set<String> ALLOWED_HOSTS = new HashSet<>(Arrays.asList(
            "jyutdict.org",
            "www.jyutdict.org"
    ));
    private static volatile ApiClient instance;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public static ApiClient getInstance() {
        if (instance == null) {
            synchronized (ApiClient.class) {
                if (instance == null) instance = new ApiClient();
            }
        }
        return instance;
    }

    private ApiClient() {
    }

    public void get(String pathAndQuery, Callback callback) {
        request(pathAndQuery, callback);
    }

    private void request(
            String pathAndQuery,
            Callback callback
    ) {
        executor.execute(() -> execute(pathAndQuery, callback));
    }

    private void execute(
            String pathAndQuery,
            Callback callback
    ) {
        HttpURLConnection connection = null;
        try {
            URL url = permittedRequestUrl(pathAndQuery.startsWith("https://")
                    || pathAndQuery.startsWith("http://")
                    ? pathAndQuery
                    : BASE_URL + pathAndQuery);
            int redirects = 0;
            while (true) {
                connection = (HttpURLConnection) url.openConnection();
                configure(connection);
                int status = connection.getResponseCode();
                validateResponseHeaders(connection);
                if (isRedirect(status)) {
                    URL redirect = resolveRedirect(
                            url, connection.getHeaderField("Location"), redirects);
                    connection.disconnect();
                    connection = null;
                    url = redirect;
                    redirects++;
                    continue;
                }

                rejectAdvertisedOversize(connection);
                InputStream rawStream = status >= 400
                        ? connection.getErrorStream()
                        : connection.getInputStream();
                String rawBody = readBody(
                        rawStream, connection.getContentEncoding(), MAX_RESPONSE_CHARS);
                JSONObject json = rawBody.isEmpty() ? new JSONObject() : new JSONObject(rawBody);
                if (status >= 200 && status < 300) {
                    deliver(callback, json, null);
                } else {
                    deliver(callback, null, json.optString("error", "HTTP " + status));
                }
                return;
            }
        } catch (IOException | JSONException exception) {
            deliver(callback, null, exception.getMessage());
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static void configure(HttpURLConnection connection) {
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(10_000);
        connection.setReadTimeout(15_000);
        connection.setUseCaches(false);
        connection.setRequestProperty("Accept", "application/json");
        connection.setRequestProperty("Accept-Encoding", "gzip");
        connection.setRequestProperty("User-Agent", "Jyutdict-Android");
    }

    private static URL permittedRequestUrl(String requestUrl) throws IOException {
        URL url = new URL(requestUrl);
        if (!"https".equalsIgnoreCase(url.getProtocol())
                || url.getUserInfo() != null
                || !ALLOWED_HOSTS.contains(host(url))) {
            throw new IOException("Untrusted request URL");
        }
        return url;
    }

    static URL resolveRedirect(URL current, String location, int redirectCount)
            throws IOException {
        if (redirectCount >= MAX_REDIRECTS) {
            throw new IOException("Too many redirects");
        }
        if (location == null || location.trim().isEmpty()) {
            throw new IOException("Redirect without Location");
        }
        URL target = new URL(current, location.trim());
        if (!isAllowedRedirect(current, target)) {
            throw new IOException("Untrusted redirect target");
        }
        return target;
    }

    static boolean isAllowedRedirect(URL current, URL target) {
        if (target == null
                || !"https".equalsIgnoreCase(target.getProtocol())
                || target.getUserInfo() != null) {
            return false;
        }
        return sameOrigin(current, target) || ALLOWED_HOSTS.contains(host(target));
    }

    private static boolean sameOrigin(URL left, URL right) {
        return left != null
                && right != null
                && "https".equalsIgnoreCase(left.getProtocol())
                && host(left).equals(host(right))
                && effectivePort(left) == effectivePort(right);
    }

    private static String host(URL url) {
        String value = url == null ? "" : url.getHost();
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }

    private static int effectivePort(URL url) {
        if (url.getPort() != -1) return url.getPort();
        return "https".equalsIgnoreCase(url.getProtocol()) ? 443 : 80;
    }

    private static boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303
                || status == 307 || status == 308;
    }

    private static void rejectAdvertisedOversize(HttpURLConnection connection)
            throws IOException {
        if (connection.getContentLength() > MAX_RESPONSE_BYTES) {
            throw new IOException("Advertised response exceeded " + MAX_RESPONSE_CHARS);
        }
    }

    private static void validateResponseHeaders(HttpURLConnection connection)
            throws IOException {
        Map<String, List<String>> fields = connection.getHeaderFields();
        if (fields == null) return;
        int fieldCount = 0;
        int totalChars = 0;
        for (Map.Entry<String, List<String>> field : fields.entrySet()) {
            if (field.getKey() == null) continue;
            List<String> values = field.getValue();
            if (values == null) continue;
            for (String value : values) {
                fieldCount++;
                totalChars += field.getKey().length() + (value == null ? 0 : value.length());
                if (fieldCount > MAX_HEADER_FIELDS || totalChars > MAX_HEADER_CHARS) {
                    throw new IOException("Response headers too large");
                }
            }
        }
    }

    static String readBody(InputStream stream, String contentEncoding, int maxChars)
            throws IOException {
        if (stream == null) return "";
        if (maxChars < 0) throw new IllegalArgumentException("maxChars must not be negative");
        InputStream decoded = contentEncoding != null
                && contentEncoding.toLowerCase(Locale.ROOT).contains("gzip")
                ? new GZIPInputStream(stream)
                : stream;
        StringBuilder result = new StringBuilder(Math.min(maxChars, READ_BUFFER_CHARS));
        try (InputStream input = decoded;
             InputStreamReader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
            char[] buffer = new char[READ_BUFFER_CHARS];
            int count;
            while ((count = reader.read(buffer)) != -1) {
                if (count > maxChars - result.length()) {
                    throw new IOException("Response exceeded " + MAX_RESPONSE_CHARS + " characters");
                }
                result.append(buffer, 0, count);
            }
        }
        return result.toString();
    }

    private void deliver(Callback callback, JSONObject response, String error) {
        String message = response == null && (error == null || error.isEmpty())
                ? "Network request failed" : error;
        mainHandler.post(() -> callback.onComplete(response, message));
    }

    public interface Callback {
        void onComplete(JSONObject response, String errorMessage);
    }
}
