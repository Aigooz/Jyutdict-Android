package cc.ecisr.jyutdict;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.os.Bundle;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 23)
public class ResultFragmentStateTest {
    @Test
    public void oversizedResultNeverFallsBackIntoTheSavedStateBundle() {
        Bundle state = new Bundle();
        String oversized = "x".repeat(ResultFragment.INLINE_STATE_LIMIT + 1);
        String cacheKey = ResultFragment.rawResultCacheKey(oversized);

        ResultFragment.saveRawResultState(state, oversized, cacheKey);

        assertFalse(state.containsKey("received_data"));
        assertEquals(cacheKey, state.getString("received_data_cache_key"));
        assertTrue(state.getBoolean(ResultFragment.STATE_REBUILD_REQUIRED, false));
    }
}
