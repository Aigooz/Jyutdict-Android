package cc.ecisr.jyutdict;

import static org.junit.Assert.*;

import android.content.Context;
import android.net.Uri;
import androidx.test.core.app.ApplicationProvider;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.json.JSONException;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 23)
public class TaishanDictionaryImportTest {
    @Test
    public void validImportPersistsAndInvalidReplacementPreservesData() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        File source = new File(context.getCacheDir(), "user-dictionary.json");
        write(source, "{\"entries\":[{\"id\":\"user-1\",\"headword\":\"sample\",\"search\":\"sample\"}]}");
        TaishanDictionary.importDictionary(context, Uri.fromFile(source));
        assertTrue(TaishanDictionary.isImported(context));
        assertEquals("sample", TaishanDictionary.load(context).get(0).headword);
        write(source, "{\"entries\":[]}");
        try {
            TaishanDictionary.importDictionary(context, Uri.fromFile(source));
            fail("Empty dictionary must be rejected");
        } catch (JSONException expected) {
            assertEquals("sample", TaishanDictionary.load(context).get(0).headword);
        }
        File stored = new File(context.getFilesDir(), "taishan-dictionary.v1.json");
        assertTrue(stored.length() > 20);
    }

    @Test
    public void duplicateIdsAreRejected() throws Exception {
        try {
            TaishanEntry.fromJson("{\"entries\":[{\"id\":\"same\",\"search\":\"a\"},{\"id\":\"same\",\"search\":\"b\"}]}");
            fail("Duplicate IDs must be rejected");
        } catch (JSONException expected) {
            assertTrue(expected.getMessage().contains("Duplicate"));
        }
    }

    @Test
    public void ipaFieldsKeepRawAndDisplaySemantics() throws Exception {
        TaishanEntry entry = TaishanEntry.fromJson(
                "{\"entries\":[{\"id\":\"id\",\"search\":\"a\","
                        + "\"ipa\":\"raw-ipa\",\"ipa_display\":\"display-ipa\"}]}").get(0);

        assertEquals("display-ipa", entry.ipa);
        assertEquals("raw-ipa", entry.rawIpa);
    }

    @Test
    public void missingIpaFieldsFallbackToEachOther() throws Exception {
        TaishanEntry rawOnly = TaishanEntry.fromJson(
                "{\"entries\":[{\"id\":\"raw\",\"search\":\"a\","
                        + "\"ipa\":\"raw-ipa\"}]}").get(0);
        TaishanEntry displayOnly = TaishanEntry.fromJson(
                "{\"entries\":[{\"id\":\"display\",\"search\":\"a\","
                        + "\"ipa_display\":\"display-ipa\"}]}").get(0);

        assertEquals("raw-ipa", rawOnly.ipa);
        assertEquals("raw-ipa", rawOnly.rawIpa);
        assertEquals("display-ipa", displayOnly.ipa);
        assertEquals("display-ipa", displayOnly.rawIpa);
    }

    @Test
    public void pdfPageIsOnlyAFallbackForBookPage() throws Exception {
        java.util.List<TaishanEntry> entries = TaishanEntry.fromJson(
                "{\"entries\":[{\"id\":\"pdf\",\"search\":\"a\",\"pdf_page\":321},"
                        + "{\"id\":\"book\",\"search\":\"a\",\"book_page\":12,"
                        + "\"pdf_page\":321}]}");

        assertEquals(321, entries.get(0).bookPage);
        assertEquals(12, entries.get(1).bookPage);
    }

    @Test
    public void interruptedDictionaryWriteIsRecovered() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        File stored = new File(context.getFilesDir(), "taishan-dictionary.v1.json");
        File backup = new File(stored.getPath() + ".bak");
        write(backup, "{\"entries\":[{\"id\":\"recovered\",\"search\":\"a\"}]}");
        assertFalse(stored.exists());

        assertTrue(TaishanDictionary.isImported(context));
        assertTrue(stored.isFile());
        assertFalse(backup.exists());
        assertEquals("recovered", TaishanDictionary.load(context).get(0).id);
    }

    @Test
    public void entryCountIsBounded() throws Exception {
        StringBuilder json = new StringBuilder(1_500_000);
        json.append("{\"entries\":[");
        for (int index = 0; index <= TaishanEntry.MAX_ENTRIES; index++) {
            if (index > 0) json.append(',');
            json.append("{\"id\":\"id-").append(index).append("\",\"search\":\"a\"}");
        }
        json.append("]}");
        try {
            TaishanEntry.fromJson(json.toString());
            fail("Oversized entry arrays must be rejected");
        } catch (JSONException expected) {
            assertTrue(expected.getMessage().contains("Too many"));
        }
    }

    @Test
    public void fieldLengthsAreBounded() throws Exception {
        String[] fields = {
                "id", "headword", "ipa", "ipa_display", "definition",
                "category", "subcategory", "search"
        };
        for (String field : fields) {
            int limit = fieldLimit(field);
            String value = repeat('x', limit + 1);
            String entry = "{\"id\":\"id\",\"search\":\"a\",\""
                    + field + "\":\"" + value + "\"}";
            if ("id".equals(field)) {
                entry = "{\"id\":\"" + value + "\",\"search\":\"a\"}";
            } else if ("search".equals(field)) {
                entry = "{\"id\":\"id\",\"search\":\"" + value + "\"}";
            }
            try {
                TaishanEntry.fromJson("{\"entries\":[" + entry + "]}");
                fail("Oversized field must be rejected: " + field);
            } catch (JSONException expected) {
                assertTrue(expected.getMessage().contains("too long"));
            }
        }
    }

    @Test
    public void excessiveArrayDepthIsRejected() throws Exception {
        String nested = repeat('[', TaishanEntry.MAX_JSON_DEPTH)
                + "0" + repeat(']', TaishanEntry.MAX_JSON_DEPTH);
        String json = "{\"metadata\":" + nested
                + ",\"entries\":[{\"id\":\"id\",\"search\":\"a\"}]}";
        try {
            TaishanEntry.fromJson(json);
            fail("Excessive array depth must be rejected");
        } catch (JSONException expected) {
            assertTrue(expected.getMessage().contains("nesting"));
        }
    }

    @Test
    public void excessiveObjectDepthIsRejected() throws Exception {
        String nested = repeat("{\"a\":", TaishanEntry.MAX_JSON_DEPTH)
                + "0" + repeat('}', TaishanEntry.MAX_JSON_DEPTH);
        String json = "{\"metadata\":" + nested
                + ",\"entries\":[{\"id\":\"id\",\"search\":\"a\"}]}";
        try {
            TaishanEntry.fromJson(json);
            fail("Excessive object depth must be rejected");
        } catch (JSONException expected) {
            assertTrue(expected.getMessage().contains("nesting"));
        }
    }

    @Test
    public void sourceOverFileLimitIsRejectedBeforeParsing() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        File source = new File(context.getCacheDir(), "oversized-dictionary.json");
        byte[] block = new byte[8192];
        long remaining = TaishanDictionary.MAX_BYTES + 1L;
        try (FileOutputStream output = new FileOutputStream(source)) {
            while (remaining > 0) {
                int write = (int) Math.min(block.length, remaining);
                output.write(block, 0, write);
                remaining -= write;
            }
        }
        try {
            TaishanDictionary.importDictionary(context, Uri.fromFile(source));
            fail("Oversized dictionary files must be rejected");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("16 MiB"));
        }
    }

    private static int fieldLimit(String field) {
        switch (field) {
            case "id":
                return TaishanEntry.MAX_ID_LENGTH;
            case "headword":
                return TaishanEntry.MAX_HEADWORD_LENGTH;
            case "ipa":
            case "ipa_display":
                return TaishanEntry.MAX_IPA_LENGTH;
            case "definition":
                return TaishanEntry.MAX_DEFINITION_LENGTH;
            case "search":
                return TaishanEntry.MAX_SEARCH_LENGTH;
            default:
                return TaishanEntry.MAX_CATEGORY_LENGTH;
        }
    }

    private static String repeat(char value, int count) {
        StringBuilder result = new StringBuilder(count);
        for (int index = 0; index < count; index++) result.append(value);
        return result.toString();
    }

    private static String repeat(String value, int count) {
        StringBuilder result = new StringBuilder(value.length() * count);
        for (int index = 0; index < count; index++) result.append(value);
        return result.toString();
    }

    private static void write(File file, String json) throws Exception {
        try (FileOutputStream output = new FileOutputStream(file)) {
            output.write(json.getBytes(StandardCharsets.UTF_8));
        }
    }
}
