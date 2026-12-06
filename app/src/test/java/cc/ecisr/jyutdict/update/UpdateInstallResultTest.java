package cc.ecisr.jyutdict.update;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

import android.content.Intent;
import android.content.pm.PackageInstaller;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 23)
public class UpdateInstallResultTest {
    @Test
    public void forwardsPendingUserActionConfirmationIntent() {
        Intent confirmation = new Intent("install-confirmation");
        Intent result = new Intent(ApplicationProvider.getApplicationContext(),
                BackgroundUpdateWorker.class)
                .putExtra(PackageInstaller.EXTRA_STATUS,
                        PackageInstaller.STATUS_PENDING_USER_ACTION)
                .putExtra(Intent.EXTRA_INTENT, confirmation);

        UpdateInstallResult parsed = UpdateInstallResult.fromIntent(
                result, Integer.MIN_VALUE);
        assertEquals(UpdateInstallResult.State.PENDING_USER_ACTION, parsed.state());
        assertSame(confirmation, parsed.confirmationIntent());
    }

    @Test
    public void recognizesFinalSuccessAndFailure() {
        Intent success = new Intent().putExtra(
                PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_SUCCESS);
        assertEquals(UpdateInstallResult.State.SUCCEEDED,
                UpdateInstallResult.fromIntent(success, Integer.MIN_VALUE).state());

        Intent failure = new Intent()
                .putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                .putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE, "installer rejected");
        UpdateInstallResult parsed = UpdateInstallResult.fromIntent(
                failure, Integer.MIN_VALUE);
        assertEquals(UpdateInstallResult.State.FAILED, parsed.state());
        assertEquals("installer rejected", parsed.message());
    }
}
