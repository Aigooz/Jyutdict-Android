package cc.ecisr.jyutdict;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.LargeTest;

import org.junit.Test;
import org.junit.runner.RunWith;

import androidx.lifecycle.Lifecycle;

/**
 * Launch smoke test: the app must reach the started state without crashing.
 * This guards the launch path that regressed in prior releases. First-run
 * dialogs (welcome / update / notification permission) are tolerated since
 * none of them crash the activity.
 */
@RunWith(AndroidJUnit4.class)
@LargeTest
public class SmokeLaunchTest {

    @Test
    public void launchDoesNotCrash() {
        try (ActivityScenario<MainActivity> scenario =
                     ActivityScenario.launch(MainActivity.class)) {
            assertTrue("MainActivity did not reach STARTED after launch",
                    scenario.getState().isAtLeast(Lifecycle.State.STARTED));
            scenario.onActivity(activity ->
                    assertFalse("MainActivity is finishing right after launch",
                            activity.isFinishing()));
        }
    }
}
