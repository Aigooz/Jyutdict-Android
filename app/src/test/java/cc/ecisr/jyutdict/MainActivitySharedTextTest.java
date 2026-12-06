package cc.ecisr.jyutdict;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 23)
public class MainActivitySharedTextTest {
    @Test
    public void sharedTextLimitKeepsWholeCodePoints() {
        StringBuilder source = new StringBuilder();
        for (int index = 0; index < 50; index++) source.append("\uD83D\uDE00");

        String normalized = MainActivity.normalizeSharedText(source);

        assertEquals(40, normalized.codePointCount(0, normalized.length()));
        assertEquals(80, normalized.length());
        for (int index = 0; index < normalized.length(); index++) {
            char value = normalized.charAt(index);
            if (Character.isHighSurrogate(value)) {
                assertFalse(index + 1 >= normalized.length());
                assertTrue(Character.isLowSurrogate(normalized.charAt(index + 1)));
                index++;
            } else {
                assertFalse(Character.isLowSurrogate(value));
            }
        }
    }

    @Test
    public void whitespaceNormalizationRunsOnlyAfterLimit() {
        String normalized = MainActivity.normalizeSharedText(
                "  one \n two \t three  ");
        assertEquals("one two three", normalized);
    }
}
