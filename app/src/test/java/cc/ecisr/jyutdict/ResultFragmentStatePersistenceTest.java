package cc.ecisr.jyutdict;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import android.os.Bundle;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 23)
public class ResultFragmentStatePersistenceTest {
    @Test
    public void cacheKeysAreStableForContentAndUniqueAcrossInstances() {
        String first = "{\"rows\":[1,2,3]}";
        String second = "{\"rows\":[3,2,1]}";

        assertEquals(ResultFragment.rawResultCacheKey(first),
                ResultFragment.rawResultCacheKey(first));
        assertNotEquals(ResultFragment.rawResultCacheKey(first),
                ResultFragment.rawResultCacheKey(second));
    }

    @Test
    public void oversizedResultWithoutPreparedCacheDoesNotReuseAnotherInstanceKey() {
        Bundle state = new Bundle();
        String oversized = "x".repeat(ResultFragment.INLINE_STATE_LIMIT + 1);

        ResultFragment.saveRawResultState(state, oversized, null);

        assertFalse(state.containsKey("received_data"));
        assertFalse(state.containsKey("received_data_cache_key"));
        assertTrue(state.getBoolean(ResultFragment.STATE_REBUILD_REQUIRED, false));
    }

    @Test
    public void clearingAnErrorStateRemovesRawAndCachePointers() {
        Bundle state = new Bundle();
        String oversized = "x".repeat(ResultFragment.INLINE_STATE_LIMIT + 1);
        ResultFragment.saveRawResultState(
                state, oversized, ResultFragment.rawResultCacheKey(oversized));

        ResultFragment.clearSavedRawResultState(state);

        assertFalse(state.containsKey("received_data"));
        assertFalse(state.containsKey("received_data_cache_key"));
        assertFalse(state.containsKey(ResultFragment.STATE_REBUILD_REQUIRED));
    }
}
