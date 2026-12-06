package cc.ecisr.jyutdict.utils;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;

/** Small cancellable GET client which always delivers its latest result on the main thread. */
public class HttpUtil {
    private static final String TAG = "HttpUtil";
    /** Characters buffered from one response; dictionary payloads stay far below this. */
    private static final int MAX_RESPONSE_CHARS = 4_000_000;
    /** A conservative raw-byte ceiling; decoded text is still bounded per character. */
    private static final int MAX_RESPONSE_BYTES = MAX_RESPONSE_CHARS * 4;
    private static final int MAX_HEADER_FIELDS = 100;
    private static final int MAX_HEADER_CHARS = 64 * 1024;
    private static final int MAX_REDIRECTS = 5;
    private static final int READ_BUFFER_CHARS = 8 * 1024;
    private static final Set<String> ALLOWED_HOSTS = new HashSet<>(Arrays.asList(
            "jyutdict.org",
            "www.jyutdict.org"
    ));

    public enum ErrorKind { INVALID_REQUEST, TIMEOUT, NETWORK, HTTP, RESPONSE_TOO_LARGE }

    /** Raised when a server sends more text than this client is willing to buffer. */
    public static final class ResponseTooLargeException extends IOException {
        public ResponseTooLargeException(String detail) {
            super(detail);
        }
    }

    public interface Callback {
        void onSuccess(String body);
        void onFailure(RequestError error);
    }

    public record RequestError(ErrorKind kind, int statusCode, String detail) {
            public RequestError(ErrorKind kind, int statusCode, String detail) {
                this.kind = kind;
                this.statusCode = statusCode;
                this.detail = detail == null ? "" : detail;
            }

            @NonNull
            @Override
            public String toString() {
                return kind == ErrorKind.HTTP && statusCode > 0
                        ? String.valueOf(statusCode)
                        : kind.name().toLowerCase(Locale.ROOT);
            }
        }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private int connectTimeoutMillis = 5000, readTimeoutMillis = 5000;
    private int generation;
    private volatile Thread worker;
    private volatile HttpURLConnection connection;

    public synchronized HttpUtil setTimeouts(int connectMillis, int readMillis) {
        connectTimeoutMillis = Math.max(1000, connectMillis);
        readTimeoutMillis = Math.max(1000, readMillis);
        return this;
    }

    public synchronized void enqueue(String requestUrl, Callback callback) {
        cancelActive();
        int requestGeneration = ++generation;
        if (requestUrl == null || requestUrl.isEmpty()) {
            deliver(requestGeneration, () -> callback.onFailure(new RequestError(
                    ErrorKind.INVALID_REQUEST, 0, "Missing URL")));
            return;
        }
        int connectTimeout = connectTimeoutMillis, readTimeout = readTimeoutMillis;
        worker = new Thread(() -> execute(requestGeneration, requestUrl, callback,
                connectTimeout, readTimeout), "JyutdictHttp");
        worker.start();
    }

    public synchronized void cancel() {
        generation++;
        cancelActive();
    }

    private void cancelActive() {
        HttpURLConnection activeConnection = connection;
        connection = null;
        if (activeConnection != null) activeConnection.disconnect();
        Thread activeWorker = worker;
        worker = null;
        if (activeWorker != null) activeWorker.interrupt();
    }

    private synchronized boolean isCurrent(int requestGeneration) {
        return requestGeneration == generation;
    }

    private void deliver(int requestGeneration, Runnable callback) {
        mainHandler.post(() -> {
            if (isCurrent(requestGeneration)) callback.run();
        });
    }

    private void execute(int requestGeneration, String requestUrl, Callback callback,
                         int connectTimeout, int readTimeout) {
        HttpURLConnection activeConnection = null;
        try {
            URL url = permittedRequestUrl(requestUrl);
            Log.i(TAG, "request: " + url.getPath());
            int redirects = 0;
            while (true) {
                activeConnection = (HttpURLConnection) url.openConnection();
                synchronized (this) {
                    if (!isCurrent(requestGeneration)) return;
                    connection = activeConnection;
                }
                configure(activeConnection, connectTimeout, readTimeout);

                int statusCode = activeConnection.getResponseCode();
                validateResponseHeaders(activeConnection);
                if (isRedirect(statusCode)) {
                    URL redirect = resolveRedirect(
                            url, activeConnection.getHeaderField("Location"), redirects);
                    disconnect(activeConnection);
                    activeConnection = null;
                    url = redirect;
                    redirects++;
                    continue;
                }
                if (statusCode >= 200 && statusCode < 300) {
                    rejectAdvertisedOversize(activeConnection);
                    InputStream stream = activeConnection.getInputStream();
                    String encoding = activeConnection.getContentEncoding();
                    if (encoding != null
                            && encoding.toLowerCase(Locale.ROOT).contains("gzip")) {
                        stream = new GZIPInputStream(stream);
                    }
                    String body = readBody(stream);
                    Log.i(TAG, "received, LEN = " + body.length());
                    deliver(requestGeneration, () -> callback.onSuccess(body));
                } else {
                    RequestError error = new RequestError(
                            ErrorKind.HTTP, statusCode, "HTTP " + statusCode);
                    deliver(requestGeneration, () -> callback.onFailure(error));
                }
                return;
            }
        } catch (SocketTimeoutException exception) {
            RequestError error = new RequestError(
                    ErrorKind.TIMEOUT, 0, exception.getMessage());
            deliver(requestGeneration, () -> callback.onFailure(error));
        } catch (ResponseTooLargeException exception) {
            Log.w(TAG, "response rejected: " + exception.getMessage());
            RequestError error = new RequestError(
                    ErrorKind.RESPONSE_TOO_LARGE, 0, exception.getMessage());
            deliver(requestGeneration, () -> callback.onFailure(error));
        } catch (IOException exception) {
            if (isCurrent(requestGeneration) && !Thread.currentThread().isInterrupted()) {
                Log.w(TAG, "request failed: " + exception.getClass().getSimpleName());
                RequestError error = new RequestError(
                        ErrorKind.NETWORK, 0, exception.getMessage());
                deliver(requestGeneration, () -> callback.onFailure(error));
            }
        } finally {
            if (activeConnection != null) activeConnection.disconnect();
            synchronized (this) {
                if (connection == activeConnection) connection = null;
                if (worker == Thread.currentThread()) worker = null;
            }
        }
    }

    private static void configure(
            HttpURLConnection connection, int connectTimeout, int readTimeout) throws IOException {
        connection.setInstanceFollowRedirects(false);
        connection.setRequestMethod("GET");
        connection.setConnectTimeout(connectTimeout);
        connection.setReadTimeout(readTimeout);
        connection.setUseCaches(false);
        connection.setRequestProperty("Accept", "application/json");
        connection.setRequestProperty("Accept-Encoding", "gzip");
    }

    private static void disconnect(HttpURLConnection connection) {
        connection.disconnect();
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

    private static boolean isRedirect(int statusCode) {
        return statusCode == 301 || statusCode == 302 || statusCode == 303
                || statusCode == 307 || statusCode == 308;
    }

    private static void rejectAdvertisedOversize(HttpURLConnection connection)
            throws ResponseTooLargeException {
        int contentLength = connection.getContentLength();
        if (contentLength > MAX_RESPONSE_BYTES) {
            throw new ResponseTooLargeException("Advertised body too large");
        }
    }

    private static void validateResponseHeaders(HttpURLConnection connection)
            throws ResponseTooLargeException {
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
                    throw new ResponseTooLargeException("Response headers too large");
                }
            }
        }
    }

    static String readBody(InputStream stream) throws IOException {
        return readBody(stream, MAX_RESPONSE_CHARS);
    }

    static String readBody(InputStream stream, int maxChars) throws IOException {
        if (stream == null) return "";
        if (maxChars < 0) throw new IllegalArgumentException("maxChars must not be negative");
        StringBuilder result = new StringBuilder(Math.min(maxChars, READ_BUFFER_CHARS));
        try (InputStream input = stream;
             InputStreamReader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
            char[] buffer = new char[READ_BUFFER_CHARS];
            int count;
            while ((count = reader.read(buffer)) != -1) {
                if (count > maxChars - result.length()) {
                    throw new ResponseTooLargeException("Body exceeded " + maxChars);
                }
                result.append(buffer, 0, count);
            }
        }
        return result.toString();
    }
}
