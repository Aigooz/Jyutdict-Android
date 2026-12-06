package cc.ecisr.jyutdict;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.WebSettings;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.JavascriptInterface;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;

import org.json.JSONException;
import org.json.JSONObject;

import cc.ecisr.jyutdict.utils.ApiUrlBuilder;
import cc.ecisr.jyutdict.utils.ChineseTextConverter;
import cc.ecisr.jyutdict.databinding.ActivityLocationReaderBinding;
import cc.ecisr.jyutdict.utils.DiskTextCache;
import cc.ecisr.jyutdict.utils.HttpUtil;
import cc.ecisr.jyutdict.utils.ImmersiveBarUtil;
import cc.ecisr.jyutdict.utils.MarkdownUtil;
import cc.ecisr.jyutdict.utils.MotionUtil;
import cc.ecisr.jyutdict.utils.PhonologyHtmlRenderer;
import cc.ecisr.jyutdict.utils.ThemeUtil;

/** 地點介紹與程序音系表共用的只讀頁。 */
public class LocationReaderActivity extends LocalizedActivity {
    private static final String URL_API_BASE = "https://jyutdict.org/api/v1.0/";
    private static final String STATE_LOADING = "reader_loading";
    private static final String EXTRA_MODE = "mode";
    private static final String EXTRA_LOCATION_ID = "location_id";
    private static final String EXTRA_LOCATION_NAME = "location_name";
    private static final String EXTRA_SHEET_STATISTIC = "sheet_statistic";
    private static final String MODE_ARTICLE = "article";
    private static final String MODE_PHONOLOGY = "phonology";
    private static final String STATE_PHONOLOGY_SCROLL = "phonology_scroll";
    private static final long ARTICLE_CACHE_MAX_AGE = 24L * 60L * 60L * 1000L;
    private static final long PHONOLOGY_CACHE_FALLBACK_MAX_AGE =
            7L * 24L * 60L * 60L * 1000L;

    private ActivityLocationReaderBinding binding;
    private final HttpUtil request = new HttpUtil();
    private String mode;
    private String locationName;
    private String sheetStatistic;
    private int locationId;
    private boolean loading;
    private int phonologyScrollLeft;

    public static Intent articleIntent(Context context, String locationName) {
        return new Intent(context, LocationReaderActivity.class)
                .putExtra(EXTRA_MODE, MODE_ARTICLE)
                .putExtra(EXTRA_LOCATION_NAME, locationName);
    }

    public static Intent phonologyIntent(Context context, int locationId, String locationName,
                                         String sheetStatistic) {
        return new Intent(context, LocationReaderActivity.class)
                .putExtra(EXTRA_MODE, MODE_PHONOLOGY)
                .putExtra(EXTRA_LOCATION_ID, locationId)
                .putExtra(EXTRA_LOCATION_NAME, locationName)
                .putExtra(EXTRA_SHEET_STATISTIC, sheetStatistic);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        setTheme(ThemeUtil.isNightMode(this) ? R.style.DarkTheme : R.style.AppTheme);
        super.onCreate(savedInstanceState);
        binding = ActivityLocationReaderBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        ImmersiveBarUtil.setImmersiveBar(this, false, !ThemeUtil.isNightMode(this));
        ImmersiveBarUtil.applyToolbarInsets(binding.toolbar);
        ImmersiveBarUtil.applyBottomInsets(binding.getRoot());

        mode = getIntent().getStringExtra(EXTRA_MODE);
        locationName = getIntent().getStringExtra(EXTRA_LOCATION_NAME);
        sheetStatistic = getIntent().getStringExtra(EXTRA_SHEET_STATISTIC);
        locationId = getIntent().getIntExtra(EXTRA_LOCATION_ID, -1);
        if (locationName == null) locationName = "";
        if (sheetStatistic == null) sheetStatistic = "";

        setSupportActionBar(binding.toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
            getSupportActionBar().setTitle(
                    MODE_PHONOLOGY.equals(mode)
                            ? getString(R.string.location_phonology_title,
                                    ChineseTextConverter.display(locationName))
                            : getString(R.string.location_article_title,
                                    ChineseTextConverter.display(locationName))
            );
        }

        configureWebView();
        boolean restoredRequestInFlight = savedInstanceState != null
                && savedInstanceState.getBoolean(STATE_LOADING);
        binding.readerError.setOnClickListener(v -> load(true));
        if (savedInstanceState != null && MODE_PHONOLOGY.equals(mode)) {
            phonologyScrollLeft = savedInstanceState.getInt(STATE_PHONOLOGY_SCROLL, 0);
        }
        load(restoredRequestInFlight);
    }

    private void configureWebView() {
        WebSettings settings = binding.readerWebView.getSettings();
        settings.setJavaScriptEnabled(MODE_PHONOLOGY.equals(mode));
        settings.setDomStorageEnabled(false);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        settings.setSupportZoom(true);
        settings.setUseWideViewPort(false);
        settings.setLoadWithOverviewMode(false);
        settings.setTextZoom(105);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        if (MODE_PHONOLOGY.equals(mode)) {
            binding.readerWebView.setWebChromeClient(new WebChromeClient());
            binding.readerWebView.addJavascriptInterface(
                    new PhonologyScrollBridge(), "Android");
        }
        binding.readerWebView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                Uri uri = Uri.parse(url);
                String scheme = uri.getScheme();
                if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) {
                    startActivity(new Intent(Intent.ACTION_VIEW, uri));
                    return true;
                }
                return false;
            }
        });
    }

    private final class PhonologyScrollBridge {
        @JavascriptInterface
        public void onPhonologyScroll(int scrollLeft) {
            phonologyScrollLeft = Math.max(scrollLeft, 0);
        }
    }

    private void load(boolean forceNetwork) {
        loading = true;
        MotionUtil.showOnly(binding.readerStateContainer, binding.readerProgress,
                binding.readerProgress, binding.readerError, binding.readerWebView);

        if (!forceNetwork) {
            long maxAge = MODE_PHONOLOGY.equals(mode)
                    ? (sheetStatistic.isEmpty()
                            ? PHONOLOGY_CACHE_FALLBACK_MAX_AGE
                            : Long.MAX_VALUE)
                    : ARTICLE_CACHE_MAX_AGE;
            String cached = DiskTextCache.readFresh(this, cacheKey(), maxAge);
            if (cached != null) {
                if (showResponse(cached)) {
                    loading = false;
                    return;
                }
            }
        }

        ApiUrlBuilder url;
        if (MODE_PHONOLOGY.equals(mode)) {
            if (locationId < 1) {
                showError(R.string.location_phonology_unavailable);
                return;
            }
            url = ApiUrlBuilder.from(URL_API_BASE, "phonology")
                    .add("area_id", locationId);
        } else {
            url = ApiUrlBuilder.from(URL_API_BASE, "articles/")
                    .add("location_name", locationName)
                    .add("type", "location");
        }
        request.enqueue(url.build(), new HttpUtil.Callback() {
            @Override
            public void onSuccess(String body) {
                if (isFinishing() || isDestroyed()) return;
                if (showResponse(body)) {
                    loading = false;
                    DiskTextCache.write(LocationReaderActivity.this, cacheKey(), body);
                    return;
                }
                showStaleOrError(R.string.error_tips_data);
            }

            @Override
            public void onFailure(HttpUtil.RequestError error) {
                if (isFinishing() || isDestroyed()) return;
                int message = !MODE_PHONOLOGY.equals(mode)
                        && error != null
                        && error.kind() == HttpUtil.ErrorKind.HTTP
                        && (error.statusCode() == 404 || error.statusCode() == 410)
                        ? R.string.location_article_unavailable
                        : R.string.info_load_error_retry;
                showStaleOrError(message);
            }
        });
    }

    private void showStaleOrError(int errorMessage) {
        String stale = DiskTextCache.readAny(this, cacheKey());
        if (stale != null && showResponse(stale)) {
            loading = false;
            return;
        }
        if (stale != null) DiskTextCache.remove(this, cacheKey());
        loading = false;
        showError(errorMessage);
    }

    private String cacheKey() {
        return MODE_PHONOLOGY.equals(mode)
                ? "location_phonology_" + locationId + "_" + sheetStatistic
                : "location_article_" + locationName;
    }

    private boolean showResponse(String raw) {
        try {
            JSONObject response = new JSONObject(raw);
            String html;
            if (MODE_PHONOLOGY.equals(mode)) {
                html = PhonologyHtmlRenderer.render(response, ThemeUtil.isNightMode(this));
            } else {
                JSONObject article = response.optJSONObject("article");
                if (article == null || article.optString("content", "").isEmpty()) {
                    return false;
                }
                html = MarkdownUtil.toHtml(
                        article.optString("content", ""),
                        "https://jyutdict.org/",
                        ThemeUtil.isNightMode(this)
                );
                html = ChineseTextConverter.display(html);
            }
            String htmlToLoad = html;
            if (MODE_PHONOLOGY.equals(mode)) {
                htmlToLoad = PhonologyHtmlRenderer.withScrollLeft(html, phonologyScrollLeft);
            }
            if (htmlToLoad == null || htmlToLoad.isEmpty()) return false;
            binding.readerWebView.loadDataWithBaseURL(
                    "https://jyutdict.org/",
                    htmlToLoad,
                    "text/html",
                    "UTF-8",
                    null
            );
            MotionUtil.showOnly(binding.readerStateContainer, binding.readerWebView,
                    binding.readerProgress, binding.readerError, binding.readerWebView);
            return true;
        } catch (JSONException | RuntimeException e) {
            return false;
        }
    }

    private void showError(int message) {
        loading = false;
        binding.readerError.setText(message);
        MotionUtil.showOnly(binding.readerStateContainer, binding.readerError,
                binding.readerProgress, binding.readerError, binding.readerWebView);
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        outState.putBoolean(STATE_LOADING, loading);
        if (binding != null) {
            outState.putInt(STATE_PHONOLOGY_SCROLL, phonologyScrollLeft);
        }
        super.onSaveInstanceState(outState);
    }

    @Override
    public boolean onSupportNavigateUp() {
        getOnBackPressedDispatcher().onBackPressed();
        return true;
    }

    @Override
    protected void onDestroy() {
        request.cancel();
        if (binding != null) {
            binding.readerWebView.stopLoading();
            binding.readerWebView.setWebViewClient(null);
            binding.readerWebView.destroy();
            binding = null;
        }
        super.onDestroy();
    }
}
