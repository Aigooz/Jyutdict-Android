package cc.ecisr.jyutdict.update;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Restricts update traffic to HTTPS hosts controlled by GitHub. */
final class UpdateUrlPolicy {
    private static final Set<String> TRUSTED_HOSTS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
            "github.com",
            "api.github.com",
            "raw.githubusercontent.com",
            "objects.githubusercontent.com",
            "release-assets.githubusercontent.com",
            "github-releases.githubusercontent.com"
    )));
    private static final Pattern RELEASE_ASSET_S3_HOST = Pattern.compile(
            "github-production-release-asset-2e65be"
                    + "\\.s3(?:[.-][a-z0-9-]+)*\\.amazonaws\\.com");

    private UpdateUrlPolicy() {}

    static URL requireTrusted(String rawUrl) throws IOException {
        if (rawUrl == null || rawUrl.trim().isEmpty()) {
            throw new IOException("Missing update URL");
        }
        try {
            return checkedUri(new URI(rawUrl.trim())).toURL();
        } catch (URISyntaxException exception) {
            throw new IOException("Malformed update URL", exception);
        }
    }

    static URL resolveRedirect(URL current, String location) throws IOException {
        if (location == null || location.trim().isEmpty()) {
            throw new IOException("Redirect without a destination");
        }
        try {
            URI base = current.toURI();
            URI resolved = base.resolve(new URI(location.trim()));
            return checkedUri(resolved).toURL();
        } catch (URISyntaxException exception) {
            throw new IOException("Malformed update redirect", exception);
        }
    }

    static boolean isAllowedHost(String host) {
        if (host == null || host.isEmpty()) return false;
        String normalized = host.toLowerCase(Locale.ROOT);
        return TRUSTED_HOSTS.contains(normalized)
                || RELEASE_ASSET_S3_HOST.matcher(normalized).matches();
    }

    static boolean isRedirectStatus(int status) {
        return status == 301 || status == 302 || status == 303
                || status == 307 || status == 308;
    }

    private static URI checkedUri(URI uri) throws IOException {
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            throw new IOException("Update URL must use HTTPS");
        }
        if (uri.getRawUserInfo() != null || uri.getHost() == null) {
            throw new IOException("Update URL must not contain credentials");
        }
        int port = uri.getPort();
        if (port != -1 && port != 443) {
            throw new IOException("Update URL must use the HTTPS port");
        }
        if (!isAllowedHost(uri.getHost())) {
            throw new IOException("Untrusted update host: " + uri.getHost());
        }
        return uri;
    }
}
