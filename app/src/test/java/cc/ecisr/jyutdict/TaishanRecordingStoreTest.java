package cc.ecisr.jyutdict;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 23)
public class TaishanRecordingStoreTest {
    @Test
    public void startupCleanupRemovesOnlyAbandonedImportFiles() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        File directory = new File(context.getFilesDir(), "taishan-recordings");
        assertTrue(directory.isDirectory() || directory.mkdirs());
        TaishanRecordingStore store = new TaishanRecordingStore(context);

        File abandoned = File.createTempFile("import-", ".audio", directory);
        File finalAudio = new File(directory, repeat('a', 64) + ".audio");
        File unrelated = new File(directory, "import-note.audio");
        write(abandoned, "partial");
        write(finalAudio, "complete");
        write(unrelated, "keep");

        assertEquals(1, store.cleanupPendingImports());
        assertFalse(abandoned.exists());
        assertTrue(finalAudio.isFile());
        assertTrue(unrelated.isFile());
    }

    @Test
    public void importSpaceReservesTwoCopiesAndMargin() throws Exception {
        long sourceSize = 4L * 1024 * 1024;
        long required = 2 * sourceSize + TaishanRecordingStore.RESERVE_BYTES;
        assertEquals(required, TaishanRecordingStore.minimumImportBytes(sourceSize));

        TaishanRecordingStore.ensureImportSpace(required, sourceSize);
        try {
            TaishanRecordingStore.ensureImportSpace(required - 1, sourceSize);
            fail("Insufficient two-copy space must be rejected");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("Insufficient"));
        }
    }

    @Test
    public void commitSpaceAndSourceLimitAreBounded() throws Exception {
        long copied = 8L * 1024 * 1024;
        TaishanRecordingStore.ensureCommitSpace(
                copied + TaishanRecordingStore.RESERVE_BYTES, copied);
        try {
            TaishanRecordingStore.ensureCommitSpace(
                    copied + TaishanRecordingStore.RESERVE_BYTES - 1, copied);
            fail("Insufficient commit space must be rejected");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("Insufficient"));
        }
        try {
            TaishanRecordingStore.minimumImportBytes(TaishanRecordingStore.MAX_BYTES + 1);
            fail("Oversized audio must be rejected before space reservation");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("Invalid"));
        }
    }

    @Test
    public void storageKeyIsStableOpaqueDigest() throws Exception {
        TaishanEntry entry = TaishanEntry.fromJson(
                "{\"entries\":[{\"id\":\"id\",\"headword\":\"word\","
                        + "\"ipa\":\"ipa\",\"search\":\"word\"}]}").get(0);
        String key = TaishanRecordingStore.storageKey(entry);
        assertEquals(64, key.length());
        assertTrue(key.matches("[0-9a-f]{64}"));
        assertEquals(key, TaishanRecordingStore.storageKey(entry));
    }

    @Test
    public void recordingKeyCannotCollideAcrossDelimiterCharacters() throws Exception {
        TaishanEntry first = TaishanEntry.fromJson(
                "{\"entries\":[{\"id\":\"a:b\",\"headword\":\"c\","
                        + "\"ipa\":\"d\",\"search\":\"a\"}]}").get(0);
        TaishanEntry second = TaishanEntry.fromJson(
                "{\"entries\":[{\"id\":\"a\",\"headword\":\"b:c\","
                        + "\"ipa\":\"d\",\"search\":\"a\"}]}").get(0);

        assertFalse(TaishanRecordingStore.key(first)
                .equals(TaishanRecordingStore.key(second)));
        assertFalse(TaishanRecordingStore.storageKey(first)
                .equals(TaishanRecordingStore.storageKey(second)));
    }

    @Test
    public void legacyRecordingFileRemainsReadable() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        TaishanEntry entry = TaishanEntry.fromJson(
                "{\"entries\":[{\"id\":\"id\",\"headword\":\"word\","
                        + "\"ipa\":\"raw\",\"search\":\"word\"}]}").get(0);
        File directory = new File(context.getFilesDir(), "taishan-recordings");
        assertTrue(directory.isDirectory() || directory.mkdirs());
        File legacy = new File(directory, sha256("taishan:id:word:raw") + ".audio");
        write(legacy, "complete");

        TaishanRecordingStore store = new TaishanRecordingStore(context);

        assertEquals(legacy, store.file(entry));
        assertTrue(store.contains(entry));
    }

    @Test
    public void unknownSourceLengthUsesMaximumBoundedReservation() throws Exception {
        long required = TaishanRecordingStore.minimumImportBytes(
                TaishanRecordingStore.MAX_BYTES);
        TaishanRecordingStore.ensureImportSpace(
                required, TaishanRecordingStore.MAX_BYTES);
        try {
            TaishanRecordingStore.ensureImportSpace(
                    required - 1, TaishanRecordingStore.MAX_BYTES);
            fail("Unknown-length imports must reserve for the maximum source size");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("Insufficient"));
        }
    }

    private static String sha256(String value) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8));
        StringBuilder result = new StringBuilder(digest.length * 2);
        for (byte item : digest) {
            result.append(Character.forDigit((item >> 4) & 15, 16));
            result.append(Character.forDigit(item & 15, 16));
        }
        return result.toString();
    }

    private static void write(File file, String value) throws Exception {
        try (FileOutputStream output = new FileOutputStream(file)) {
            output.write(value.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String repeat(char value, int count) {
        StringBuilder result = new StringBuilder(count);
        for (int index = 0; index < count; index++) result.append(value);
        return result.toString();
    }
}
