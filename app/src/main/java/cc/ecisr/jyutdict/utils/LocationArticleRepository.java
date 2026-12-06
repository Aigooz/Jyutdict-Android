package cc.ecisr.jyutdict.utils;

import android.content.Context;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import cc.ecisr.jyutdict.struct.LocationInfo;

/**
 * 地點文章目錄及別名的一次性讀取層。
 *
 * 目錄快取一天；同一進程的並發卡片共用一次請求。這比逐地點發送 exists 請求更省伺服器。
 */
public final class LocationArticleRepository {
    private static final String URL =
            "https://jyutdict.org/api/v1.0/articles/?list=1&type=location";
    private static final String CACHE_KEY = "location_article_directory_v1";
    private static final long MAX_AGE = 24L * 60L * 60L * 1000L;

    private static final Object LOCK = new Object();
    private static final Map<String, String> RESOLVED_NAMES = new HashMap<>();
    private static final Map<String, String> LOCATION_INFO_NAMES = new HashMap<>();
    private static final Set<String> AVAILABLE_NAMES = new HashSet<>();
    private static final ArrayList<Pending> PENDING = new ArrayList<>();
    private static boolean ready;
    private static boolean directoryVerified;
    private static boolean loading;
    private static HttpUtil request;
    private static long generation;
    private static long cacheEpoch;

    private LocationArticleRepository() {
    }

    public interface Callback {
        void onResult(Result result);
    }

    public enum Status {
        SUCCESS,
        NOT_FOUND,
        NETWORK_ERROR,
        INVALID_CONTENT,
        ABORTED
    }

    public static final class Result {
        public final String requestedName;
        public final String resolvedName;
        /**
         * Unknown and transient states stay openable so the reader can retry;
         * only definitive absence, invalid content, or cancellation disable it.
         */
        public final boolean articleAvailable;
        public final Status status;
        public final LocationInfo.Location location;

        Result(String requestedName, String resolvedName, String locationInfoName,
               Status status) {
            this.requestedName = requestedName;
            this.resolvedName = resolvedName;
            this.status = status;
            this.articleAvailable = status != Status.NOT_FOUND
                    && status != Status.INVALID_CONTENT
                    && status != Status.ABORTED;
            this.location = LocationInfo.findByName(locationInfoName);
        }

        public boolean redirected() {
            return !requestedName.equals(resolvedName);
        }
    }

    public static void lookup(Context context, String requestedName, Callback callback) {
        Context appContext = context.getApplicationContext();
        String cleanName = requestedName == null ? "" : requestedName.trim();
        String cached = DiskTextCache.readFresh(appContext, CACHE_KEY, MAX_AGE);
        Directory cachedDirectory = cached == null ? null : parseDirectory(cached);
        Result immediateResult = null;

        synchronized (LOCK) {
            if (!ready && cachedDirectory != null) {
                publishDirectoryLocked(cachedDirectory);
                ready = true;
                directoryVerified = true;
            }
            if (ready) {
                Result cachedResult = resultForLocked(cleanName);
                if (cachedResult.status == Status.SUCCESS || directoryVerified) {
                    immediateResult = cachedResult;
                }
            }
            if (immediateResult == null) {
                PENDING.add(new Pending(cleanName, callback));
                if (!loading) {
                    loading = true;
                    final long requestGeneration = ++generation;
                    request = new HttpUtil();
                    request.enqueue(URL, new HttpUtil.Callback() {
                        @Override
                        public void onSuccess(String body) {
                            finishLoad(appContext, body, false, requestGeneration);
                        }

                        @Override
                        public void onFailure(HttpUtil.RequestError error) {
                            finishLoad(appContext, null, true, requestGeneration);
                        }
                    });
                }
            }
        }

        if (immediateResult != null) callback.onResult(immediateResult);
    }

    private static void finishLoad(Context context, String response, boolean requestFailed,
                                   long requestGeneration) {
        Directory responseDirectory = response == null ? null : parseDirectory(response);
        Directory staleDirectory = null;
        if (responseDirectory == null) {
            String stale = DiskTextCache.readAny(context, CACHE_KEY);
            if (stale != null) staleDirectory = parseDirectory(stale);
        }
        Status failureStatus = requestFailed ? Status.NETWORK_ERROR : Status.INVALID_CONTENT;
        ArrayList<Pending> callbacks;
        ArrayList<Result> results = new ArrayList<>();
        synchronized (LOCK) {
            if (requestGeneration != generation) return;
            boolean responseParsed = responseDirectory != null;
            boolean readyAfterLoad = responseParsed || staleDirectory != null;
            if (responseDirectory != null) {
                publishDirectoryLocked(responseDirectory);
            } else if (staleDirectory != null) {
                publishDirectoryLocked(staleDirectory);
            } else {
                clearDirectoryLocked();
            }
            ready = readyAfterLoad;
            directoryVerified = responseParsed;
            loading = false;
            request = null;
            callbacks = new ArrayList<>(PENDING);
            PENDING.clear();
            for (Pending pending : callbacks) {
                Result result = readyAfterLoad
                        ? resultForLocked(pending.requestedName)
                        : failureResult(pending.requestedName, failureStatus);
                if (!responseParsed
                        && (result.status == Status.NOT_FOUND || !readyAfterLoad)) {
                    result = failureResult(pending.requestedName, failureStatus);
                }
                results.add(result);
            }
        }
        if (responseDirectory != null) DiskTextCache.write(context, CACHE_KEY, response);
        for (int index = 0; index < callbacks.size(); index++) {
            callbacks.get(index).callback.onResult(results.get(index));
        }
    }

    public static void clearMemoryCache() {
        ArrayList<Pending> cancelled;
        synchronized (LOCK) {
            generation++;
            cacheEpoch++;
            if (request != null) request.cancel();
            request = null;
            ready = false;
            directoryVerified = false;
            loading = false;
            cancelled = new ArrayList<>(PENDING);
            PENDING.clear();
            clearDirectoryLocked();
        }
        for (Pending pending : cancelled) {
            pending.callback.onResult(failureResult(
                    pending.requestedName, Status.ABORTED));
        }
    }

    static long cacheEpoch() {
        synchronized (LOCK) {
            return cacheEpoch;
        }
    }

    private static Result resultForLocked(String requestedName) {
        String resolved = RESOLVED_NAMES.containsKey(requestedName)
                ? RESOLVED_NAMES.get(requestedName)
                : requestedName;
        boolean available = AVAILABLE_NAMES.contains(requestedName)
                || AVAILABLE_NAMES.contains(resolved);
        return new Result(
                requestedName,
                resolved,
                LOCATION_INFO_NAMES.containsKey(resolved)
                        ? LOCATION_INFO_NAMES.get(resolved)
                        : resolved,
                available ? Status.SUCCESS : Status.NOT_FOUND
        );
    }

    private static Result failureResult(String requestedName, Status status) {
        return new Result(requestedName, requestedName, requestedName, status);
    }

    @Nullable
    private static Directory parseDirectory(String raw) {
        try {
            JSONObject root = new JSONObject(raw);
            JSONArray articles = root.optJSONArray("articles");
            if (articles == null) return null;
            Directory directory = new Directory();
            for (int i = 0; i < articles.length(); i++) {
                JSONObject article = articles.optJSONObject(i);
                if (article == null) continue;
                String canonical = article.optString("location_name", "").trim();
                if (canonical.isEmpty()) continue;
                directory.resolvedNames.put(canonical, canonical);
                directory.availableNames.add(canonical);
                JSONArray aliases = article.optJSONArray("aliases");
                ArrayList<String> articleNames = new ArrayList<>();
                articleNames.add(canonical);
                if (aliases != null) {
                    for (int aliasIndex = 0; aliasIndex < aliases.length(); aliasIndex++) {
                        String alias = aliases.optString(aliasIndex, "").trim();
                        if (alias.isEmpty()) continue;
                        articleNames.add(alias);
                        directory.resolvedNames.put(alias, canonical);
                        directory.availableNames.add(alias);
                    }
                }
                for (String articleName : articleNames) {
                    if (LocationInfo.findByName(articleName) != null) {
                        directory.locationInfoNames.put(canonical, articleName);
                        break;
                    }
                }
            }
            return directory;
        } catch (JSONException e) {
            return null;
        }
    }

    private static void publishDirectoryLocked(Directory directory) {
        clearDirectoryLocked();
        RESOLVED_NAMES.putAll(directory.resolvedNames);
        LOCATION_INFO_NAMES.putAll(directory.locationInfoNames);
        AVAILABLE_NAMES.addAll(directory.availableNames);
    }

    private static void clearDirectoryLocked() {
        RESOLVED_NAMES.clear();
        LOCATION_INFO_NAMES.clear();
        AVAILABLE_NAMES.clear();
    }

    private static final class Directory {
        final Map<String, String> resolvedNames = new HashMap<>();
        final Map<String, String> locationInfoNames = new HashMap<>();
        final Set<String> availableNames = new HashSet<>();
    }

    private record Pending(String requestedName, Callback callback) {
    }
}
