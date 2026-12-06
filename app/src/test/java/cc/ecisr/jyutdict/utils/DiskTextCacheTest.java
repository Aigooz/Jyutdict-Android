package cc.ecisr.jyutdict.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;
import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.TimeUnit;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 23)
public class DiskTextCacheTest {
    private static final long DAY_MILLIS = TimeUnit.DAYS.toMillis(1);
    private Context context;

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        DiskTextCache.clear(context);
        LocationArticleRepository.clearMemoryCache();
    }

    @Test
    public void writesAreReadableAndRemovable() {
        assertNull(DiskTextCache.readAny(context, "entry-1"));
        DiskTextCache.write(context, "entry-1", "字表");
        assertEquals("字表", DiskTextCache.readAny(context, "entry-1").trim());
        DiskTextCache.remove(context, "entry-1");
        assertNull(DiskTextCache.readAny(context, "entry-1"));
    }

    @Test
    public void freshReadRespectsAge() {
        DiskTextCache.write(context, "article", "內文");
        assertNotNull(DiskTextCache.readFresh(context, "article", 60_000L));
        touchAllEntriesTo(context, System.currentTimeMillis() - 2 * DAY_MILLIS);
        assertNull(DiskTextCache.readFresh(context, "article", DAY_MILLIS));
    }

    @Test
    public void laterWritesPruneEntriesOlderThanTheRetentionWindow() {
        DiskTextCache.write(context, "stale", "舊結果");
        touchAllEntriesTo(context, System.currentTimeMillis() - 31 * DAY_MILLIS);
        DiskTextCache.write(context, "fresh", "新結果");
        assertNull(DiskTextCache.readAny(context, "stale"));
        assertNotNull(DiskTextCache.readAny(context, "fresh"));
    }

    @Test
    public void failedWritesDoNotCreateCacheEntries() throws Exception {
        DiskTextCache.clear(context);
        File blockedDirectory = new File(context.getCacheDir(), "readonly_http");
        assertFalse(blockedDirectory.isDirectory());
        assertTrue(blockedDirectory.createNewFile());
        try {
            assertFalse(DiskTextCache.write(context, "failed", "不應寫入"));
            assertNull(DiskTextCache.readAny(context, "failed"));
        } finally {
            blockedDirectory.delete();
        }
    }

    @Test
    public void repositoryClearAbortsEveryPendingLookupAndAdvancesEpoch() throws Exception {
        long previousEpoch = LocationArticleRepository.cacheEpoch();
        Field loadingField = LocationArticleRepository.class.getDeclaredField("loading");
        loadingField.setAccessible(true);
        loadingField.setBoolean(null, true);
        AtomicReference<LocationArticleRepository.Status> firstStatus =
                new AtomicReference<>();
        AtomicReference<LocationArticleRepository.Status> secondStatus =
                new AtomicReference<>();

        LocationArticleRepository.lookup(context, "first",
                result -> firstStatus.set(result.status));
        LocationArticleRepository.lookup(context, "second",
                result -> secondStatus.set(result.status));
        LocationArticleRepository.clearMemoryCache();

        assertEquals(LocationArticleRepository.Status.ABORTED, firstStatus.get());
        assertEquals(LocationArticleRepository.Status.ABORTED, secondStatus.get());
        assertEquals(previousEpoch + 1, LocationArticleRepository.cacheEpoch());
    }

    @Test
    public void clearingHttpCacheDoesNotDeleteLargeResultState() {
        assertTrue(ResultPageStore.write(context, "result-page-test", "large-result"));
        DiskTextCache.write(context, "article", "cached-article");

        DiskTextCache.clear(context);

        assertEquals("large-result",
                ResultPageStore.readAny(context, "result-page-test").trim());
        assertNull(DiskTextCache.readAny(context, "article"));
        ResultPageStore.remove(context, "result-page-test");
    }

    private static void touchAllEntriesTo(Context context, long timestamp) {
        File[] files = new File(context.getCacheDir(), "readonly_http").listFiles();
        if (files == null) return;
        for (File file : files) {
            if (file.isFile()) file.setLastModified(timestamp);
        }
    }
}
