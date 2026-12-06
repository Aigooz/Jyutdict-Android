package cc.ecisr.jyutdict;

import android.util.JsonReader;
import android.util.JsonToken;

import androidx.annotation.NonNull;

import org.json.JSONException;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** One normalized entry from a user-provided Taishan dictionary. */
public final class TaishanEntry {
    static final int MAX_ENTRIES = 50_000;
    static final int MAX_JSON_DEPTH = 8;
    static final int MAX_ID_LENGTH = 128;
    static final int MAX_HEADWORD_LENGTH = 256;
    static final int MAX_IPA_LENGTH = 512;
    static final int MAX_DEFINITION_LENGTH = 16_384;
    static final int MAX_CATEGORY_LENGTH = 512;
    static final int MAX_SEARCH_LENGTH = 32_768;
    static final int MAX_BOOK_PAGE = 1_000_000;
    private static final Pattern SEARCH_SEPARATOR = Pattern.compile("\\s+");

    public final String id;
    public final String headword;
    public final String ipa;
    public final String rawIpa;
    public final String definition;
    public final String category;
    public final String subcategory;
    public final int bookPage;
    private final String filterText;

    private TaishanEntry(String id, String headword, String ipa, String rawIpa,
                         String definition, String category, String subcategory,
                         int bookPage, String search) throws JSONException {
        requireLength("id", id, MAX_ID_LENGTH);
        requireLength("headword", headword, MAX_HEADWORD_LENGTH);
        requireLength("ipa_display", ipa, MAX_IPA_LENGTH);
        requireLength("ipa", rawIpa, MAX_IPA_LENGTH);
        requireLength("definition", definition, MAX_DEFINITION_LENGTH);
        requireLength("category", category, MAX_CATEGORY_LENGTH);
        requireLength("subcategory", subcategory, MAX_CATEGORY_LENGTH);
        requireLength("search", search, MAX_SEARCH_LENGTH);
        if (bookPage < 0 || bookPage > MAX_BOOK_PAGE) {
            throw new JSONException("Invalid Taishan book_page");
        }

        String normalizedSearch = search.toLowerCase(Locale.ROOT);
        if (id.trim().isEmpty() || normalizedSearch.trim().isEmpty()) {
            throw new JSONException("Invalid Taishan entry");
        }

        this.id = id;
        this.headword = headword;
        this.ipa = ipa;
        this.rawIpa = rawIpa;
        this.definition = definition;
        this.category = category;
        this.subcategory = subcategory;
        this.bookPage = bookPage;
        filterText = normalizedSearch;
    }

    public static List<TaishanEntry> fromJson(@NonNull String json) throws JSONException {
        try (StringReader reader = new StringReader(json)) {
            return fromJson(reader);
        }
    }

    static List<TaishanEntry> fromJson(@NonNull Reader source) throws JSONException {
        JsonReader reader = new JsonReader(source);
        try {
            List<TaishanEntry> entries = parseDocument(reader);
            if (reader.peek() != JsonToken.END_DOCUMENT) {
                throw new JSONException("Unexpected Taishan JSON content");
            }
            return entries;
        } catch (IOException | IllegalArgumentException | IllegalStateException exception) {
            JSONException failure = new JSONException("Invalid Taishan JSON");
            failure.initCause(exception);
            throw failure;
        }
    }

    private static List<TaishanEntry> parseDocument(JsonReader reader)
            throws IOException, JSONException {
        int rootDepth = 1;
        List<TaishanEntry> entries = null;
        reader.beginObject();
        while (reader.hasNext()) {
            String name = reader.nextName();
            if ("entries".equals(name)) {
                if (entries != null) throw new JSONException("Duplicate Taishan entries");
                entries = parseEntries(reader, rootDepth);
            } else {
                skipValue(reader, rootDepth);
            }
        }
        reader.endObject();
        if (entries == null) throw new JSONException("Missing Taishan entries");
        if (entries.isEmpty()) throw new JSONException("Taishan dictionary is empty");
        return entries;
    }

    private static List<TaishanEntry> parseEntries(JsonReader reader, int parentDepth)
            throws IOException, JSONException {
        int arrayDepth = enterContainer(parentDepth, "array");
        List<TaishanEntry> entries = new ArrayList<>(1024);
        Set<String> ids = new HashSet<>(2048);
        reader.beginArray();
        while (reader.hasNext()) {
            if (entries.size() >= MAX_ENTRIES) {
                throw new JSONException("Too many Taishan entries");
            }
            TaishanEntry entry = parseEntry(reader, arrayDepth);
            if (!ids.add(entry.id)) throw new JSONException("Duplicate Taishan entry ID");
            entries.add(entry);
        }
        reader.endArray();
        return entries;
    }

    private static TaishanEntry parseEntry(JsonReader reader, int parentDepth)
            throws IOException, JSONException {
        int objectDepth = enterContainer(parentDepth, "object");
        String id = null;
        String headword = "";
        String rawIpa = null;
        String ipaDisplay = null;
        String definition = "";
        String category = "";
        String subcategory = "";
        String search = "";
        int bookPage = -1;
        int pdfPage = -1;

        reader.beginObject();
        while (reader.hasNext()) {
            String name = reader.nextName();
            switch (name) {
                case "id":
                    id = readString(reader, name, true);
                    break;
                case "headword":
                    headword = readString(reader, name, false);
                    break;
                case "ipa":
                    rawIpa = readString(reader, name, false);
                    break;
                case "ipa_display":
                    ipaDisplay = readString(reader, name, false);
                    break;
                case "definition":
                    definition = readString(reader, name, false);
                    break;
                case "category":
                    category = readString(reader, name, false);
                    break;
                case "subcategory":
                    subcategory = readString(reader, name, false);
                    break;
                case "book_page":
                    bookPage = readBoundedInt(reader, name, bookPage);
                    break;
                case "pdf_page":
                    pdfPage = readBoundedInt(reader, name, pdfPage);
                    break;
                case "search":
                    search = readString(reader, name, false);
                    break;
                default:
                    skipValue(reader, objectDepth);
                    break;
            }
        }
        reader.endObject();
        if (id == null) throw new JSONException("Missing Taishan entry ID");
        String displayIpa = ipaDisplay == null
                ? (rawIpa == null ? "" : rawIpa) : ipaDisplay;
        String resolvedRawIpa = rawIpa == null ? displayIpa : rawIpa;
        int resolvedBookPage = bookPage >= 0 ? bookPage : pdfPage >= 0 ? pdfPage : 0;
        return new TaishanEntry(id, headword, displayIpa,
                resolvedRawIpa, definition, category,
                subcategory, resolvedBookPage, search);
    }

    private static int readBoundedInt(JsonReader reader, String field, int fallback)
            throws IOException, JSONException {
        if (reader.peek() == JsonToken.NULL) {
            reader.nextNull();
            return fallback;
        }
        if (reader.peek() != JsonToken.NUMBER) {
            throw new JSONException("Invalid Taishan " + field);
        }
        int value = reader.nextInt();
        if (value < 0 || value > MAX_BOOK_PAGE) {
            throw new JSONException("Invalid Taishan " + field);
        }
        return value;
    }

    private static String readString(JsonReader reader, String field, boolean required)
            throws IOException, JSONException {
        switch (reader.peek()) {
            case STRING:
                return checkedString(field, reader.nextString());
            case NUMBER:
                return checkedString(field, reader.nextString());
            case BOOLEAN:
                return checkedString(field, Boolean.toString(reader.nextBoolean()));
            case NULL:
                reader.nextNull();
                return required ? null : "";
            default:
                throw new JSONException("Invalid Taishan " + field);
        }
    }

    private static String checkedString(String field, String value) throws JSONException {
        if (value == null) return "";
        requireLength(field, value, limitFor(field));
        return value;
    }

    private static int limitFor(String field) {
        switch (field) {
            case "id":
                return MAX_ID_LENGTH;
            case "headword":
                return MAX_HEADWORD_LENGTH;
            case "ipa":
            case "ipa_display":
                return MAX_IPA_LENGTH;
            case "definition":
                return MAX_DEFINITION_LENGTH;
            case "search":
                return MAX_SEARCH_LENGTH;
            case "category":
            case "subcategory":
            default:
                return MAX_CATEGORY_LENGTH;
        }
    }

    private static void requireLength(String field, String value, int limit)
            throws JSONException {
        if (value != null && value.length() > limit) {
            throw new JSONException("Taishan " + field + " is too long");
        }
    }

    private static int enterContainer(int parentDepth, String type) throws JSONException {
        int depth = parentDepth + 1;
        if (depth > MAX_JSON_DEPTH) {
            throw new JSONException("Taishan JSON " + type + " nesting is too deep");
        }
        return depth;
    }

    private static void skipValue(JsonReader reader, int parentDepth)
            throws IOException, JSONException {
        switch (reader.peek()) {
            case BEGIN_ARRAY: {
                int depth = enterContainer(parentDepth, "array");
                reader.beginArray();
                while (reader.hasNext()) skipValue(reader, depth);
                reader.endArray();
                break;
            }
            case BEGIN_OBJECT: {
                int depth = enterContainer(parentDepth, "object");
                reader.beginObject();
                while (reader.hasNext()) {
                    reader.nextName();
                    skipValue(reader, depth);
                }
                reader.endObject();
                break;
            }
            default:
                reader.skipValue();
                break;
        }
    }

    public boolean matches(@NonNull String query, String categoryFilter) {
        return matches(compileFilter(query, categoryFilter));
    }

    static SearchFilter compileFilter(@NonNull String query, String categoryFilter) {
        String normalized = query.trim().toLowerCase(Locale.ROOT);
        String[] terms = normalized.isEmpty()
                ? new String[0] : SEARCH_SEPARATOR.split(normalized);
        return new SearchFilter(categoryFilter, terms);
    }

    boolean matches(@NonNull SearchFilter filter) {
        if (filter.category != null && !filter.category.equals(category)) return false;
        for (String term : filter.terms) {
            if (!filterText.contains(term)) return false;
        }
        return true;
    }

    static final class SearchFilter {
        private final String category;
        private final String[] terms;

        private SearchFilter(String category, String[] terms) {
            this.category = category;
            this.terms = terms;
        }
    }
}
