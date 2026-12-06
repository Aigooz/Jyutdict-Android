package cc.ecisr.jyutdict.update;

import android.content.Context;
import android.content.SharedPreferences;

public final class UpdateSettings {
    private static final String PREFERENCES = "settings";
    private static final String TOKEN_KEY = "github_update_token";
    private static final String LAST_NOTIFIED_KEY = "last_notified_update_release";
    private static final String DISMISSED_BUILD_KEY = "dismissed_update_build";
    private static final String VERIFIED_DIGEST_PREFIX = "verified_update_digest:";
    private static final String BACKGROUND_GENERATION_KEY =
            "background_update_generation";

    private UpdateSettings() {}

    public static void clearLegacyToken(Context context) {
        SharedPreferences settings = preferences(context);
        if (settings.contains(TOKEN_KEY)) settings.edit().remove(TOKEN_KEY).apply();
    }

    public static String getLastNotifiedReleaseKey(Context context) {
        return preferences(context).getString(LAST_NOTIFIED_KEY, "");
    }

    public static void setLastNotifiedReleaseKey(Context context, String releaseKey) {
        preferences(context).edit()
                .putString(LAST_NOTIFIED_KEY, releaseKey == null ? "" : releaseKey)
                .apply();
    }

    public static int getDismissedBuild(Context context) {
        return preferences(context).getInt(DISMISSED_BUILD_KEY, 0);
    }

    public static void setDismissedBuild(Context context, int buildNumber) {
        preferences(context).edit()
                .putInt(DISMISSED_BUILD_KEY, Math.max(0, buildNumber))
                .apply();
    }

    static synchronized long nextBackgroundGeneration(Context context) {
        SharedPreferences settings = preferences(context);
        long generation = settings.getLong(BACKGROUND_GENERATION_KEY, 0L) + 1L;
        settings.edit().putLong(BACKGROUND_GENERATION_KEY, generation).commit();
        return generation;
    }

    static synchronized void invalidateBackgroundGeneration(Context context) {
        nextBackgroundGeneration(context);
    }

    static boolean isCurrentBackgroundGeneration(Context context, long generation) {
        return generation > 0
                && preferences(context).getLong(BACKGROUND_GENERATION_KEY, 0L)
                == generation;
    }

    static String getVerifiedDigest(Context context,
                                    AppUpdateClient.ReleaseInfo release) {
        return preferences(context).getString(verifiedDigestKey(release), "");
    }

    static void setVerifiedDigest(Context context,
                                  AppUpdateClient.ReleaseInfo release,
                                  String digest) {
        if (digest == null || digest.isEmpty()) {
            clearVerifiedDigest(context, release);
            return;
        }
        preferences(context).edit()
                .putString(verifiedDigestKey(release), digest)
                .apply();
    }

    static void clearVerifiedDigest(Context context,
                                    AppUpdateClient.ReleaseInfo release) {
        preferences(context).edit()
                .remove(verifiedDigestKey(release))
                .apply();
    }

    private static String verifiedDigestKey(AppUpdateClient.ReleaseInfo release) {
        return VERIFIED_DIGEST_PREFIX + release.tagName() + "|"
                + release.buildNumber() + "|" + release.assetName();
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
    }
}
