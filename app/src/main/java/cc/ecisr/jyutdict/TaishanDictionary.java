package cc.ecisr.jyutdict;

import android.content.Context;
import android.net.Uri;
import android.util.AtomicFile;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.work.Data;
import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.Operation;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import org.json.JSONException;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;

/** Loads user-provided dictionary data; book contents are not redistributed. */
public final class TaishanDictionary {
    private static final String FILE_NAME = "taishan-dictionary.v1.json";
    private static final String TEMP_PREFIX = "import-dictionary-";
    private static final String TEMP_SUFFIX = ".tmp";
    private static final String WORK_NAME = "taishan_dictionary_import";
    private static final String KEY_URI = "uri";
    private static final int BUFFER_SIZE = 32 * 1024;
    static final int MAX_BYTES = 16 * 1024 * 1024;
    private static volatile List<TaishanEntry> cache;

    private TaishanDictionary() {}

    interface EnqueueCallback {
        void onResult(@NonNull UUID workId, @Nullable Throwable failure);
    }

    static synchronized List<TaishanEntry> load(Context context)
            throws IOException, JSONException {
        List<TaishanEntry> loaded = cache;
        if (loaded != null) return loaded;

        try (InputStream input = storedFile(context).openRead();
             Reader reader = createReader(input)) {
            List<TaishanEntry> entries = Collections.unmodifiableList(
                    TaishanEntry.fromJson(reader));
            cache = entries;
            return entries;
        }
    }

    static boolean isImported(Context context) {
        AtomicFile stored = storedFile(context);
        File base = stored.getBaseFile();
        File backup = new File(base.getPath() + ".bak");
        if (!base.exists() && !backup.exists()) return false;
        try (InputStream ignored = stored.openRead()) {
            return true;
        } catch (IOException | RuntimeException exception) {
            return false;
        }
    }

    static synchronized void importDictionary(Context context, Uri uri)
            throws IOException, JSONException {
        File pending = createPendingFile(context);
        try {
            copyBounded(context, uri, pending);
            List<TaishanEntry> entries = parse(pending);
            replaceStoredFile(context, pending);
            cache = Collections.unmodifiableList(entries);
        } finally {
            pending.delete();
        }
    }

    static UUID enqueueImport(Context context, Uri uri) {
        return enqueueImport(context, uri, null);
    }

    static UUID enqueueImport(Context context, Uri uri,
                              @Nullable EnqueueCallback callback) {
        Data input = new Data.Builder().putString(KEY_URI, uri.toString()).build();
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(ImportWorker.class)
                .setInputData(input)
                .build();
        UUID workId = request.getId();
        Operation operation = WorkManager.getInstance(context.getApplicationContext())
                .enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, request);
        if (callback != null) {
            operation.getResult().addListener(() -> {
                try {
                    operation.getResult().get();
                    callback.onResult(workId, null);
                } catch (ExecutionException exception) {
                    callback.onResult(workId, exception.getCause() == null
                            ? exception : exception.getCause());
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    callback.onResult(workId, exception);
                }
            }, ContextCompat.getMainExecutor(context.getApplicationContext()));
        }
        return workId;
    }

    private static AtomicFile storedFile(Context context) {
        return new AtomicFile(new File(context.getFilesDir(), FILE_NAME));
    }

    private static Reader createReader(InputStream input) throws IOException {
        return new InputStreamReader(input, StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT));
    }

    private static List<TaishanEntry> parse(File file)
            throws IOException, JSONException {
        try (InputStream input = new BufferedInputStream(new FileInputStream(file), BUFFER_SIZE);
             Reader reader = createReader(input)) {
            return TaishanEntry.fromJson(reader);
        }
    }

    private static File createPendingFile(Context context) throws IOException {
        File directory = context.getCacheDir();
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IOException("Cannot create dictionary cache");
        }
        removeStalePendingFiles(directory);
        return File.createTempFile(TEMP_PREFIX, TEMP_SUFFIX, directory);
    }

    private static void removeStalePendingFiles(File directory) {
        File[] files = directory.listFiles((dir, name) ->
                name.startsWith(TEMP_PREFIX) && name.endsWith(TEMP_SUFFIX));
        if (files == null) return;
        for (File file : files) {
            if (file.isFile()) file.delete();
        }
    }

    private static void copyBounded(Context context, Uri uri, File destination)
            throws IOException {
        try (InputStream input = context.getContentResolver().openInputStream(uri)) {
            if (input == null) throw new IOException("Cannot open dictionary");
            try (BufferedInputStream buffered = new BufferedInputStream(input, BUFFER_SIZE);
                 BufferedOutputStream output =
                         new BufferedOutputStream(new FileOutputStream(destination), BUFFER_SIZE)) {
                byte[] buffer = new byte[BUFFER_SIZE];
                long total = 0;
                int count;
                while ((count = buffered.read(buffer)) != -1) {
                    if (Thread.currentThread().isInterrupted()) {
                        throw new IOException("Dictionary import cancelled");
                    }
                    total += count;
                    if (total > MAX_BYTES) throw new IOException("Dictionary exceeds 16 MiB");
                    output.write(buffer, 0, count);
                }
            }
        }
    }

    private static void replaceStoredFile(Context context, File pending)
            throws IOException {
        AtomicFile file = storedFile(context);
        FileOutputStream output = null;
        try (InputStream input =
                     new BufferedInputStream(new FileInputStream(pending), BUFFER_SIZE)) {
            output = file.startWrite();
            byte[] buffer = new byte[BUFFER_SIZE];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new IOException("Dictionary import cancelled");
                }
                output.write(buffer, 0, count);
            }
            file.finishWrite(output);
            output = null;
        } catch (IOException | RuntimeException exception) {
            if (output != null) file.failWrite(output);
            throw exception;
        }
    }

    /**
     * WorkManager owns the URI after the picker returns, so configuration changes and
     * Activity destruction cannot discard an already accepted import.
     */
    public static final class ImportWorker extends Worker {
        public ImportWorker(@NonNull Context context, @NonNull WorkerParameters parameters) {
            super(context, parameters);
        }

        @NonNull
        @Override
        public Result doWork() {
            Context context = getApplicationContext();
            String uriValue = getInputData().getString(KEY_URI);
            if (uriValue == null) {
                TaishanActivity.recordImportResult(context, false, getId(), false);
                return Result.failure();
            }
            Uri uri = Uri.parse(uriValue);
            boolean success = false;
            try {
                importDictionary(context, uri);
                success = true;
                return Result.success();
            } catch (Exception exception) {
                TaishanActivity.logImportFailure("dictionary_import", exception);
                return Result.failure();
            } finally {
                TaishanActivity.recordImportResult(context, false, getId(), success);
                TaishanActivity.releaseImportUriPermission(context, uri);
                TaishanActivity.notifyImportFinished(context, false, success);
            }
        }
    }
}
