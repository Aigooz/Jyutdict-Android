package cc.ecisr.jyutdict.update;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;

/** Parses the result Intent delivered through PackageInstaller's PendingIntent. */
public final class UpdateInstallResult {
    public enum State {
        NONE,
        PENDING_USER_ACTION,
        SUCCEEDED,
        FAILED
    }

    private final State state;
    private final Intent confirmationIntent;
    private final String message;

    private UpdateInstallResult(State state, Intent confirmationIntent, String message) {
        this.state = state;
        this.confirmationIntent = confirmationIntent;
        this.message = message;
    }

    public static UpdateInstallResult fromIntent(Intent intent, int fallbackStatus) {
        if (intent == null) return none();
        int status = intent.getIntExtra(
                PackageInstaller.EXTRA_STATUS, fallbackStatus);
        if (status == Integer.MIN_VALUE) return none();

        CharSequence statusMessage = intent.getCharSequenceExtra(
                PackageInstaller.EXTRA_STATUS_MESSAGE);
        String message = statusMessage == null ? "" : statusMessage.toString();
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirmation = parcelableIntent(intent);
            return confirmation == null
                    ? new UpdateInstallResult(
                            State.FAILED, null, "Installer confirmation is missing")
                    : new UpdateInstallResult(
                            State.PENDING_USER_ACTION, confirmation, message);
        }
        if (status == PackageInstaller.STATUS_SUCCESS
                || (status == Activity.RESULT_OK && fallbackStatus != Integer.MIN_VALUE)) {
            return new UpdateInstallResult(State.SUCCEEDED, null, message);
        }
        return new UpdateInstallResult(State.FAILED, null, message);
    }

    public static UpdateInstallResult fromActivityResult(int resultCode, Intent data) {
        int fallback = resultCode == Activity.RESULT_OK
                ? PackageInstaller.STATUS_SUCCESS
                : PackageInstaller.STATUS_FAILURE;
        if (data == null) {
            return new UpdateInstallResult(
                    fallback == PackageInstaller.STATUS_SUCCESS
                            ? State.SUCCEEDED : State.FAILED,
                    null, "");
        }
        return fromIntent(data, fallback);
    }

    public State state() {
        return state;
    }

    public Intent confirmationIntent() {
        return confirmationIntent;
    }

    public String message() {
        return message;
    }

    public static void clearExtras(Intent intent) {
        if (intent == null) return;
        intent.removeExtra(PackageInstaller.EXTRA_STATUS);
        intent.removeExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        intent.removeExtra(Intent.EXTRA_INTENT);
    }

    private static Intent parcelableIntent(Intent source) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return source.getParcelableExtra(
                    Intent.EXTRA_INTENT, Intent.class);
        }
        @SuppressWarnings("deprecation")
        Intent intent = source.getParcelableExtra(Intent.EXTRA_INTENT);
        return intent;
    }

    private static UpdateInstallResult none() {
        return new UpdateInstallResult(State.NONE, null, "");
    }
}
