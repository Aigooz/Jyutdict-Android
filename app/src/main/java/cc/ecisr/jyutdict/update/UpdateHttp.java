package cc.ecisr.jyutdict.update;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;

/** Opens update connections with disabled automatic redirects and per-hop checks. */
final class UpdateHttp {
    private static final int MAX_REDIRECTS = 5;

    private UpdateHttp() {}

    static HttpURLConnection open(String rawUrl,
                                  String accept,
                                  boolean gitHubApi,
                                  String range,
                                  int connectTimeout,
                                  int readTimeout) throws IOException {
        URL current = UpdateUrlPolicy.requireTrusted(rawUrl);
        for (int redirects = 0; redirects <= MAX_REDIRECTS; redirects++) {
            checkInterrupted();
            HttpURLConnection connection =
                    (HttpURLConnection) current.openConnection();
            connection.setConnectTimeout(connectTimeout);
            connection.setReadTimeout(readTimeout);
            connection.setUseCaches(false);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("Accept", accept);
            connection.setRequestProperty("User-Agent", "Jyutdict-Android-Update");
            if (gitHubApi) {
                connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            }
            if (range != null) {
                connection.setRequestProperty("Range", range);
            }

            int status;
            try {
                status = connection.getResponseCode();
            } catch (IOException exception) {
                connection.disconnect();
                checkInterrupted();
                throw exception;
            }
            checkInterrupted();
            if (!UpdateUrlPolicy.isRedirectStatus(status)) {
                return connection;
            }
            String location = connection.getHeaderField("Location");
            connection.disconnect();
            if (location == null || location.trim().isEmpty()) {
                throw new IOException("Update redirect has no location");
            }
            current = UpdateUrlPolicy.resolveRedirect(current, location);
        }
        throw new IOException("Too many update redirects");
    }

    private static void checkInterrupted() throws IOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new java.io.InterruptedIOException("Update request cancelled");
        }
    }
}
