package cc.ecisr.jyutdict;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ProgressBar;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.preference.EditTextPreference;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.SwitchPreferenceCompat;

import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import cc.ecisr.jyutdict.databinding.ActivitySettingsBinding;
import cc.ecisr.jyutdict.databinding.DialogVersionInfoBinding;
import cc.ecisr.jyutdict.databinding.DialogVersionProgressBinding;
import cc.ecisr.jyutdict.utils.DiskTextCache;
import cc.ecisr.jyutdict.utils.LocationArticleRepository;
import cc.ecisr.jyutdict.utils.ImmersiveBarUtil;
import cc.ecisr.jyutdict.utils.MotionUtil;
import cc.ecisr.jyutdict.utils.ThemeUtil;
import cc.ecisr.jyutdict.utils.ToastUtil;
import cc.ecisr.jyutdict.update.AppUpdateClient;
import cc.ecisr.jyutdict.update.BackgroundUpdateWorker;
import cc.ecisr.jyutdict.update.UpdateDownloader;
import cc.ecisr.jyutdict.update.UpdateInstallResult;
import cc.ecisr.jyutdict.update.UpdateManager;
import cc.ecisr.jyutdict.update.UpdateSettings;

public class SettingsActivity extends LocalizedActivity {
    private static final String EXTRA_THEME_CHANGED = "theme_changed";
    private static final String EXTRA_THEME_TRANSITION = "theme_transition";
    private static final String EXTRA_LANGUAGE_CHANGED = "language_changed";
    public static final String EXTRA_SHOW_UPDATE_DIALOG = "show_update_dialog";
    private static final String SETTINGS_FRAGMENT_TAG = "settings_fragment";
    private static final int REQUEST_INSTALL_CONFIRMATION = 9102;
    private static final Pattern SEMANTIC_VERSION_PATTERN = Pattern.compile(
            "^(\\d+)\\.(\\d+)\\.(\\d+)(?:[-+].*)?$");

    DialogVersionInfoBinding versionDialogBinding;
    AlertDialog versionDialog;
    DialogVersionProgressBinding versionProgressDialogBinding;
    AlertDialog versionProgressDialog;
    UpdateDownloader.DownloadHandle downloadHandle;
    UpdateDownloader.DownloadHandle downloadCheckHandle;
    AppUpdateClient.ReleaseInfo selectedUpdate;
    long versionCheckGeneration;
    long downloadCheckGeneration;
    long downloadGeneration;

    String versionNameThis;
    int[] currentVersion;

    SettingsFragment settingsFragment;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        setTheme(ThemeUtil.isNightMode(this) ? R.style.DarkSettingsTheme : R.style.AppTheme);
        super.onCreate(savedInstanceState);
        ActivitySettingsBinding binding = ActivitySettingsBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        handlePackageInstallerResult(getIntent(), Integer.MIN_VALUE);
        if (savedInstanceState != null
                && getIntent().getBooleanExtra(EXTRA_THEME_TRANSITION, false)) {
            android.view.View content = findViewById(android.R.id.content);
            content.setAlpha(0f);
            content.post(() -> MotionUtil.fadeIn(content));
            getIntent().removeExtra(EXTRA_THEME_TRANSITION);
        }
        ImmersiveBarUtil.setImmersiveBar(this, false, !ThemeUtil.isNightMode(this));
        setSupportActionBar(binding.toolbar);
        ImmersiveBarUtil.applyToolbarInsets(binding.toolbar);
        ImmersiveBarUtil.applyBottomInsets(binding.getRoot());
        androidx.fragment.app.Fragment restoredFragment = getSupportFragmentManager()
                .findFragmentByTag(SETTINGS_FRAGMENT_TAG);
        if (restoredFragment instanceof SettingsFragment) {
            settingsFragment = (SettingsFragment) restoredFragment;
        } else {
            settingsFragment = new SettingsFragment();
            getSupportFragmentManager()
                    .beginTransaction()
                    .replace(R.id.settings, settingsFragment, SETTINGS_FRAGMENT_TAG)
                    .commitNow();
        }
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                setResult(settingsFragment.saveSettings());
                setEnabled(false);
                getOnBackPressedDispatcher().onBackPressed();
            }
        });
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        }

        versionNameThis = getInstalledVersionName();
        currentVersion = parseSemanticVersion(versionNameThis);
        UpdateManager.schedulePeriodicCheck(this);

        if (getIntent().getBooleanExtra(EXTRA_SHOW_UPDATE_DIALOG, false)) {
            getIntent().removeExtra(EXTRA_SHOW_UPDATE_DIALOG);
            binding.btnCheckVersion.post(this::showVersionDialog);
        }

        binding.btnCheckVersion.setText(getString(R.string.app_version, versionNameThis));
        binding.btnCheckVersion.setOnClickListener(v -> showVersionDialog());
        binding.btnAbout.setOnClickListener(v ->
                startActivity(new Intent(this, AboutActivity.class)));
    }

    private void showVersionDialog() {
        if (versionDialog != null && versionDialog.isShowing()) return;
        versionDialogBinding = DialogVersionInfoBinding.inflate(getLayoutInflater());
        versionDialogBinding.versionCurrent.setText(getString(
                R.string.version_current_value, versionNameThis));
        versionDialogBinding.versionCheckAction.setOnClickListener(view -> checkVersion());
        versionDialogBinding.versionUpdateAction.setOnClickListener(view -> downloadSelectedUpdate());
        versionDialogBinding.versionBackgroundAction.setOnClickListener(
                view -> downloadSelectedInBackground());
        versionDialogBinding.versionUpdateAction.setVisibility(android.view.View.GONE);
        versionDialogBinding.versionBackgroundAction.setVisibility(android.view.View.GONE);
        versionDialogBinding.versionDownloadGithub.setOnClickListener(view ->
                openUrl("https://github.com/" + BuildConfig.UPDATE_REPO + "/releases/latest"));

        versionDialog = new AlertDialog.Builder(this)
                .setTitle(R.string.version_dialog_title)
                .setView(versionDialogBinding.getRoot())
                .setNegativeButton(R.string.location_close, null)
                .create();
        versionDialog.setOnDismissListener(dialog -> {
            versionDialog = null;
            versionDialogBinding = null;
            downloadCheckGeneration++;
            if (downloadCheckHandle != null) {
                downloadCheckHandle.cancel();
                downloadCheckHandle = null;
            }
        });
        versionDialog.show();
        checkVersion();
    }

    private void checkVersion() {
        long generation = ++versionCheckGeneration;
        setVersionStatus(getString(R.string.version_status_checking));
        setVersionCheckEnabled(false);
        setVersionActionsEnabled(false);
        AppUpdateClient.fetchLatestRelease(this,
                result -> applyUpdateResult(generation, result));
    }

    private void applyUpdateResult(long generation,
                                   AppUpdateClient.UpdateResult result) {
        if (!activityAlive() || generation != versionCheckGeneration
                || versionDialogBinding == null) return;
        if (result.message() != null) {
            selectedUpdate = null;
            versionDialogBinding.versionUpdateAction.setVisibility(android.view.View.GONE);
            versionDialogBinding.versionBackgroundAction.setVisibility(android.view.View.GONE);
            setVersionStatus(result.message());
            setVersionCheckEnabled(true);
            return;
        }
        selectedUpdate = result.release();
        boolean hasUsableAsset = result.hasUpdate() && selectedUpdate != null
                && selectedUpdate.hasAsset();
        boolean showForegroundUpdate = hasUsableAsset;
        setVersionActionsEnabled(false);
        versionDialogBinding.versionUpdateAction.setVisibility(
                showForegroundUpdate ? android.view.View.VISIBLE : android.view.View.GONE);
        versionDialogBinding.versionBackgroundAction.setVisibility(
                hasUsableAsset ? android.view.View.VISIBLE : android.view.View.GONE);
        setVersionStatus(result.hasUpdate()
                ? getString(R.string.version_status_build_available,
                        selectedUpdate != null ? selectedUpdate.tagName() : "")
                : getString(R.string.version_status_current));
        setVersionCheckEnabled(true);
        if (hasUsableAsset) checkSelectedUpdateDownloaded(selectedUpdate);
    }

    private void checkSelectedUpdateDownloaded(AppUpdateClient.ReleaseInfo release) {
        if (downloadCheckHandle != null) downloadCheckHandle.cancel();
        long request = ++downloadCheckGeneration;
        downloadCheckHandle = UpdateDownloader.checkDownloaded(this, release, state -> {
            if (!activityAlive() || request != downloadCheckGeneration
                    || versionDialogBinding == null || selectedUpdate != release) {
                return;
            }
            downloadCheckHandle = null;
            boolean verified = state == UpdateDownloader.DownloadState.VERIFIED;
            versionDialogBinding.versionUpdateAction.setVisibility(android.view.View.VISIBLE);
            versionDialogBinding.versionBackgroundAction.setVisibility(
                    verified ? android.view.View.GONE : android.view.View.VISIBLE);
        });
    }

    private void downloadSelectedInBackground() {
        if (selectedUpdate == null || !selectedUpdate.hasAsset()) return;
        UpdateDownloader.cancelForegroundDownload();
        BackgroundUpdateWorker.enqueue(this, selectedUpdate);
        if (versionDialog != null) versionDialog.dismiss();
        ToastUtil.msg(this, getString(R.string.version_background_started));
    }

    private void downloadSelectedUpdate() {
        if (selectedUpdate == null || !selectedUpdate.hasAsset() || downloadHandle != null) return;
        BackgroundUpdateWorker.cancel(this);
        downloadCheckGeneration++;
        if (downloadCheckHandle != null) {
            downloadCheckHandle.cancel();
            downloadCheckHandle = null;
        }
        AppUpdateClient.ReleaseInfo release = selectedUpdate;
        long request = ++downloadGeneration;
        setVersionStatus(getString(R.string.version_download_started));
        setVersionCheckEnabled(false);
        setVersionActionsEnabled(false);
        showDownloadProgressDialog();
        downloadHandle = UpdateDownloader.downloadAndInstall(this, release,
                new UpdateDownloader.ProgressCallback() {
                    @Override
                    public void onProgress(int percent, long downloadedBytes, long totalBytes) {
                        if (!activityAlive() || request != downloadGeneration
                                || versionProgressDialogBinding == null) {
                            return;
                        }
                        ProgressBar progressBar = versionProgressDialogBinding.versionProgressBar;
                        if (totalBytes > 0) {
                            progressBar.setIndeterminate(false);
                            progressBar.setMax(100);
                            progressBar.setProgress(Math.max(0, percent));
                            versionProgressDialogBinding.versionProgressDetail.setText(getString(
                                    R.string.version_download_size_progress,
                                    formatBytes(downloadedBytes),
                                    formatBytes(totalBytes)));
                            versionProgressDialogBinding.versionProgressPercent
                                    .setText(percent + "%");
                        } else {
                            progressBar.setIndeterminate(true);
                            versionProgressDialogBinding.versionProgressDetail.setText(getString(
                                    R.string.version_download_bytes,
                                    formatBytes(downloadedBytes)));
                            versionProgressDialogBinding.versionProgressPercent.setText("--");
                        }
                    }

                    @Override
                    public void onComplete(boolean success, String message) {
                        if (!activityAlive() || request != downloadGeneration) return;
                        downloadHandle = null;
                        hideDownloadProgressDialog();
                        if (versionDialogBinding != null) {
                            setVersionActionsEnabled(true);
                            setVersionCheckEnabled(true);
                            if (success) {
                                setVersionStatus(getString(R.string.version_download_complete));
                                versionDialogBinding.versionBackgroundAction.setVisibility(
                                        android.view.View.GONE);
                            } else if (message != null
                                    && message.equals(getString(R.string.version_download_cancelled))) {
                                setVersionStatus(getString(R.string.version_download_cancelled));
                            } else {
                                setVersionStatus(getString(
                                        R.string.version_download_failed,
                                        message == null ? "" : message));
                            }
                        } else if (!success) {
                            ToastUtil.msg(SettingsActivity.this, message == null
                                    ? getString(R.string.version_status_failed)
                                    : message);
                        }
                    }
                });
    }

    private void showDownloadProgressDialog() {
        if (versionProgressDialog != null && versionProgressDialog.isShowing()) return;
        versionProgressDialogBinding = DialogVersionProgressBinding.inflate(getLayoutInflater());
        versionProgressDialogBinding.versionProgressCancel.setOnClickListener(view -> {
            if (downloadHandle != null) downloadHandle.cancel();
            if (versionProgressDialog != null) versionProgressDialog.dismiss();
        });
        versionProgressDialog = new AlertDialog.Builder(this)
                .setView(versionProgressDialogBinding.getRoot())
                .setCancelable(true)
                .create();
        versionProgressDialog.setOnDismissListener(dialog -> {
            if (downloadHandle != null) downloadHandle.cancel();
        });
        versionProgressDialog.show();
        if (versionProgressDialog.getWindow() != null) {
            versionProgressDialog.getWindow().setBackgroundDrawable(
                    new android.graphics.drawable.ColorDrawable(
                            android.graphics.Color.TRANSPARENT));
        }
    }

    private void hideDownloadProgressDialog() {
        if (versionProgressDialog != null) {
            versionProgressDialog.setOnDismissListener(null);
            versionProgressDialog.dismiss();
        }
        versionProgressDialog = null;
        versionProgressDialogBinding = null;
    }

    private boolean activityAlive() {
        return !isFinishing() && !isDestroyed();
    }

    private String formatBytes(long value) {
        if (value < 1024) return value + " B";
        double size = value / 1024.0;
        if (size < 1024) return String.format(java.util.Locale.US, "%.1f KB", size);
        size /= 1024.0;
        if (size < 1024) return String.format(java.util.Locale.US, "%.1f MB", size);
        size /= 1024.0;
        return String.format(java.util.Locale.US, "%.2f GB", size);
    }

    private String getInstalledVersionName() {
        try {
            String versionName = getPackageManager()
                    .getPackageInfo(getPackageName(), 0)
                    .versionName;
            return versionName == null ? "0.0.0" : versionName;
        } catch (PackageManager.NameNotFoundException exception) {
            return "0.0.0";
        }
    }

    private int[] parseSemanticVersion(String versionName) {
        Matcher matcher = SEMANTIC_VERSION_PATTERN.matcher(versionName);
        if (!matcher.matches()) return new int[]{0, 0, 0};
        return new int[]{
                Integer.parseInt(Objects.requireNonNull(matcher.group(1))),
                Integer.parseInt(Objects.requireNonNull(matcher.group(2))),
                Integer.parseInt(Objects.requireNonNull(matcher.group(3)))
        };
    }

    private void setVersionStatus(String status) {
        if (versionDialogBinding != null) {
            MotionUtil.setText(versionDialogBinding.versionCheckStatus, status);
        }
    }

    private void setVersionCheckEnabled(boolean enabled) {
        if (versionDialogBinding != null) {
            versionDialogBinding.versionCheckAction.setEnabled(enabled);
        }
    }

    private void setVersionActionsEnabled(boolean enabled) {
        if (versionDialogBinding == null) return;
        if (versionDialogBinding.versionUpdateAction.getVisibility() == View.VISIBLE) {
            versionDialogBinding.versionUpdateAction.setEnabled(enabled);
        }
        if (versionDialogBinding.versionBackgroundAction.getVisibility() == View.VISIBLE) {
            versionDialogBinding.versionBackgroundAction.setEnabled(enabled);
        }
    }

    private boolean handlePackageInstallerResult(Intent intent, int fallbackStatus) {
        UpdateInstallResult result = UpdateInstallResult.fromIntent(intent, fallbackStatus);
        switch (result.state()) {
            case NONE:
                return false;
            case PENDING_USER_ACTION:
                UpdateInstallResult.clearExtras(intent);
                Intent confirmation = result.confirmationIntent();
                if (confirmation == null) {
                    showInstallFailure(result.message());
                    return true;
                }
                try {
                    startActivityForResult(confirmation, REQUEST_INSTALL_CONFIRMATION);
                } catch (RuntimeException exception) {
                    showInstallFailure(exception.getMessage());
                }
                return true;
            case SUCCEEDED:
                UpdateInstallResult.clearExtras(intent);
                ToastUtil.msg(this, getString(R.string.version_download_complete));
                return true;
            case FAILED:
                UpdateInstallResult.clearExtras(intent);
                showInstallFailure(result.message());
                return true;
            default:
                return false;
        }
    }

    private void showInstallFailure(String message) {
        String detail = message == null || message.isEmpty()
                ? getString(R.string.version_status_failed)
                : message;
        ToastUtil.msg(this, getString(R.string.version_download_failed, detail));
    }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception exception) {
            ToastUtil.msg(this, getString(R.string.version_link_unavailable));
        }
    }

    @Override
    public boolean onSupportNavigateUp() {
        getOnBackPressedDispatcher().onBackPressed();
        return true;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (handlePackageInstallerResult(intent, Integer.MIN_VALUE)) return;
        if (!intent.getBooleanExtra(EXTRA_SHOW_UPDATE_DIALOG, false)) return;
        intent.removeExtra(EXTRA_SHOW_UPDATE_DIALOG);
        if (downloadHandle != null) return;
        if (versionDialog != null && versionDialog.isShowing()) {
            checkVersion();
        } else {
            showVersionDialog();
        }
    }

    @Override
    protected void onDestroy() {
        versionCheckGeneration++;
        downloadCheckGeneration++;
        downloadGeneration++;
        if (isFinishing() && downloadCheckHandle != null) {
            downloadCheckHandle.cancel();
            downloadCheckHandle = null;
        }
        if (isFinishing() && downloadHandle != null) {
            downloadHandle.cancel();
            downloadHandle = null;
        }
        if (versionProgressDialog != null) {
            versionProgressDialog.setOnDismissListener(null);
            versionProgressDialog.dismiss();
            versionProgressDialog = null;
        }
        versionProgressDialogBinding = null;
        if (versionDialog != null) {
            versionDialog.setOnDismissListener(null);
            versionDialog.dismiss();
            versionDialog = null;
        }
        versionDialogBinding = null;
        super.onDestroy();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQUEST_INSTALL_CONFIRMATION) {
            handleInstallActivityResult(resultCode, data);
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    private void handleInstallActivityResult(int resultCode, Intent data) {
        UpdateInstallResult result = UpdateInstallResult.fromActivityResult(resultCode, data);
        if (result.state() == UpdateInstallResult.State.SUCCEEDED) {
            UpdateInstallResult.clearExtras(data);
            ToastUtil.msg(this, getString(R.string.version_download_complete));
        } else {
            UpdateInstallResult.clearExtras(data);
            showInstallFailure(result.message());
        }
    }

    public static class SettingsFragment extends PreferenceFragmentCompat {
        SwitchPreferenceCompat switchAdvancedSearch;
        SwitchPreferenceCompat switchAreaColoring;
        SwitchPreferenceCompat switchPhraseMeaningDomain;
        SwitchPreferenceCompat switchReverseSearchConcise;
        EditTextPreference editAreaColoringDarkenRatio;
        SwitchPreferenceCompat switchLongPressLocationCard;
        ListPreference listThemeMode;
        SwitchPreferenceCompat switchIpaPresent;
        ListPreference listLanguageMode;
        Preference clearCache;

        @Override
        public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
            getPreferenceManager().setSharedPreferencesName("settings");
            setPreferencesFromResource(R.xml.root_preferences, rootKey);
            ensureDefaultPreferences();
            switchAdvancedSearch = findPreference("advanced_search");
            switchAreaColoring = findPreference("area_coloring");
            switchPhraseMeaningDomain = findPreference("phrase_meaning_domain");
            switchReverseSearchConcise = findPreference("reverse_search_concise");
            switchLongPressLocationCard = findPreference("long_press_location_card");
            editAreaColoringDarkenRatio = findPreference("area_coloring_darken_ratio");
            listThemeMode = findPreference("theme_mode");
            listLanguageMode = findPreference("app_locale");
            switchIpaPresent = findPreference("ipa_presence");
            clearCache = findPreference("clear_cache");
            UpdateSettings.clearLegacyToken(requireContext());
            Preference publicUpdates = findPreference("public_update_source");
            if (publicUpdates != null) {
                publicUpdates.setOnPreferenceClickListener(preference -> {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(
                            "https://github.com/" + BuildConfig.UPDATE_REPO + "/releases/latest")));
                    return true;
                });
            }

            if (listLanguageMode != null) {
                listLanguageMode.setOnPreferenceChangeListener((preference, newValue) -> {
                    preferences().edit()
                            .putString("app_locale", String.valueOf(newValue))
                            .apply();
                    requireActivity().getIntent()
                            .putExtra(EXTRA_LANGUAGE_CHANGED, true);
                    requireActivity().recreate();
                    return false;
                });
            }

            if (editAreaColoringDarkenRatio != null) {
                editAreaColoringDarkenRatio.setOnBindEditTextListener(editText ->
                        editText.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_FLAG_DECIMAL)
                );
            }
            if (listThemeMode != null) {
                listThemeMode.setOnPreferenceChangeListener((preference, newValue) -> {
                    preferences().edit()
                            .putString("theme_mode", String.valueOf(newValue))
                            .apply();
                    requireActivity().getIntent().putExtra(EXTRA_THEME_CHANGED, true);
                    requireActivity().getIntent().putExtra(EXTRA_THEME_TRANSITION, true);
                    ViewGroup content = requireActivity()
                            .findViewById(android.R.id.content);
                    int surface = ContextCompat.getColor(requireContext(),
                            ThemeUtil.isNightMode(requireContext())
                                    ? R.color.colorBackgroundDark
                                    : R.color.colorBackground);
                    MotionUtil.fadeThroughColor(
                            content, surface, requireActivity()::recreate);
                    return true;
                });
            }
            if (clearCache != null) {
                clearCache.setOnPreferenceClickListener(preference -> {
                    Context context = requireContext().getApplicationContext();
                    int deleted = DiskTextCache.clear(context);
                    LocationArticleRepository.clearMemoryCache();
                    ToastUtil.msg(
                            requireContext(),
                            getString(R.string.cache_cleared, deleted)
                    );
                    return true;
                });
            }
        }

        int saveSettings() {
            SharedPreferences preferences = preferences();
            SharedPreferences.Editor editor = preferences.edit();
            int settings = 0;
            String newThemeMode = listThemeMode.getValue();
            String oldThemeMode = preferences.getString("theme_mode", "follow_system");
            boolean themeChanged = requireActivity().getIntent()
                    .getBooleanExtra(EXTRA_THEME_CHANGED, false);
            settings |= themeChanged || !newThemeMode.equals(oldThemeMode) ? 1 << 1 : 0;
            if (requireActivity().getIntent().getBooleanExtra(EXTRA_LANGUAGE_CHANGED, false)) {
                settings |= 1 << 2;
            }

            editor.putBoolean("advanced_search", switchAdvancedSearch.isChecked());
            editor.putBoolean("area_coloring", switchAreaColoring.isChecked());
            editor.putBoolean("phrase_meaning_domain", switchPhraseMeaningDomain.isChecked());
            editor.putBoolean("reverse_search_concise", switchReverseSearchConcise.isChecked());
            editor.putBoolean("long_press_location_card", switchLongPressLocationCard == null || switchLongPressLocationCard.isChecked());
            editor.putString("theme_mode", newThemeMode);
            editor.putBoolean("ipa_presence", switchIpaPresent.isChecked());
            float darkenRatio = 0.92f;
            try {
                darkenRatio = Float.parseFloat(editAreaColoringDarkenRatio.getText());
            } catch (NumberFormatException ignored) {}
            darkenRatio = Math.max(0.2f, Math.min(2.0f, darkenRatio));
            editor.putFloat("area_coloring_darken_ratio", darkenRatio);
            editor.apply();
            settings |= switchAdvancedSearch.isChecked() ? 1 : 0;

            return settings;
        }

        private SharedPreferences preferences() {
            return requireContext().getSharedPreferences("settings", Context.MODE_PRIVATE);
        }

        private void ensureDefaultPreferences() {
            SharedPreferences preferences = preferences();
            SharedPreferences.Editor editor = preferences.edit();
            if (!preferences.contains("advanced_search")) {
                editor.putBoolean("advanced_search", false);
            }
            if (!preferences.contains("reverse_search_concise")) {
                editor.putBoolean("reverse_search_concise", true);
            }
            if (!preferences.contains("area_coloring")) {
                editor.putBoolean("area_coloring", true);
            }
            if (!preferences.contains("area_coloring_darken_ratio")) {
                editor.putFloat("area_coloring_darken_ratio", 0.92f);
            }
            if (!preferences.contains("long_press_location_card")) {
                editor.putBoolean("long_press_location_card", true);
            }
            if (!preferences.contains("phrase_meaning_domain")) {
                editor.putBoolean("phrase_meaning_domain", false);
            }
            if (!preferences.contains("ipa_presence")) {
                editor.putBoolean("ipa_presence", true);
            }
            if (!preferences.contains("theme_mode")) {
                editor.putString("theme_mode", "follow_system");
            }
            if (!preferences.contains("app_locale")) {
                editor.putString("app_locale", "system");
            }
            editor.apply();
        }
    }

}
