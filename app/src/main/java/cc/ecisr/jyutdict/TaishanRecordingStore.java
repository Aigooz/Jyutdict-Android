package cc.ecisr.jyutdict;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.provider.OpenableColumns;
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

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

/** User-supplied recordings stay separate from both the book and Cantonese reference audio. */
public final class TaishanRecordingStore {
    private static final Object FILE_LOCK = new Object();
    private static final int BUFFER_SIZE = 16 * 1024;
    private static final int STORAGE_KEY_LENGTH = 64;
    private static final String WORK_NAME = "taishan_recording_import";
    private static final String KEY_STORAGE_KEY = "storage_key";
    private static final String KEY_URI = "uri";
    private static final String PENDING_PREFIX = "import-";
    private static final String AUDIO_SUFFIX = ".audio";
    private static final int MAX_PENDING_TOKEN_LENGTH = 32;
    private static final Set<File> ACTIVE_PENDING_FILES = new HashSet<>();
    private static final AtomicBoolean STARTUP_CLEANUP_DONE = new AtomicBoolean();
    static final long MAX_BYTES = 20L * 1024 * 1024;
    static final long RESERVE_BYTES = 1024L * 1024;
    private static final long MAX_DURATION_MS = 120_000;

    private final Context context;
    private final File directory;
    private final Set<String> inspectedPaths = new HashSet<>();

    TaishanRecordingStore(Context context) {
        this.context = context.getApplicationContext();
        directory = new File(this.context.getFilesDir(), "taishan-recordings");
        if (STARTUP_CLEANUP_DONE.compareAndSet(false, true)) {
            cleanupPendingImports();
        }
    }

    interface EnqueueCallback {
        void onResult(@NonNull UUID workId, @Nullable Throwable failure);
    }

    static String key(TaishanEntry entry) {
        return "taishan:v2:"
                + lengthPrefixed(entry.id)
                + ":" + lengthPrefixed(entry.headword)
                + ":" + lengthPrefixed(entry.rawIpa);
    }

    private static String lengthPrefixed(String value) {
        return value.length() + ":" + value;
    }

    private static String legacyKey(TaishanEntry entry) {
        return "taishan:" + entry.id + ":" + entry.headword + ":" + entry.rawIpa;
    }

    static String storageKey(TaishanEntry entry) {
        return sha256Hex(key(entry));
    }

    private static String legacyStorageKey(TaishanEntry entry) {
        return sha256Hex(legacyKey(entry));
    }

    File file(TaishanEntry entry) {
        File current = fileForStorageKey(storageKey(entry));
        File legacy = fileForStorageKey(legacyStorageKey(entry));
        synchronized (FILE_LOCK) {
            return current.length() == 0 && legacy.length() > 0 ? legacy : current;
        }
    }

    private File fileForStorageKey(String storageKey) {
        requireStorageKey(storageKey);
        File file = new File(directory, storageKey + AUDIO_SUFFIX);
        synchronized (FILE_LOCK) {
            // Listing rows ask repeatedly; the interrupted-replacement repair only runs once
            // per file per session, because a new orphan backup needs a process restart.
            if (inspectedPaths.add(file.getPath())) {
                repairAtomicFile(file);
            }
        }
        return file;
    }

    private static void repairAtomicFile(File file) {
        // Android 6-10 leave a backup if an atomic replacement is interrupted.
        if (new File(file.getPath() + ".bak").isFile()) {
            try (FileInputStream ignored = new AtomicFile(file).openRead()) {
                // Opening the file restores the previous complete recording.
            } catch (IOException ignored) {}
        }
    }

    boolean contains(TaishanEntry entry) {
        return file(entry).length() > 0;
    }

    void delete(TaishanEntry entry) {
        synchronized (FILE_LOCK) {
            new AtomicFile(new File(directory, storageKey(entry) + AUDIO_SUFFIX)).delete();
            new AtomicFile(new File(directory, legacyStorageKey(entry) + AUDIO_SUFFIX)).delete();
        }
    }

    /**
     * Copies and validates first, then replaces atomically so a bad import cannot erase a good
     * take. Storage is checked for two copies before a known-size source is read and checked
     * again immediately before the atomic commit.
     */
    void importRecording(String storageKey, Uri uri) throws IOException {
        requireStorageKey(storageKey);
        ensureDirectory();
        long declaredSize = declaredSourceSize(uri);
        if (declaredSize == 0) throw new IOException("Empty audio");
        if (declaredSize > MAX_BYTES) throw new IOException("Audio too large");
        long preflightSize = declaredSize < 0 ? MAX_BYTES : declaredSize;
        ensureImportSpace(directory.getUsableSpace(), preflightSize);

        File pending = createPendingFile();
        try {
            long copied = copyRecording(uri, pending);
            if (copied == 0) throw new IOException("Empty audio");
            validate(pending);
            if (Thread.currentThread().isInterrupted()) throw new IOException("Cancelled");
            commitRecording(storageKey, pending);
        } finally {
            releasePendingFile(pending);
        }
    }

    static long minimumImportBytes(long sourceSize) throws IOException {
        if (sourceSize < 0 || sourceSize > MAX_BYTES) {
            throw new IOException("Invalid audio size");
        }
        return sourceSize * 2 + RESERVE_BYTES;
    }

    static void ensureImportSpace(long usableBytes, long sourceSize) throws IOException {
        if (usableBytes < minimumImportBytes(sourceSize)) {
            throw new IOException("Insufficient storage for audio import");
        }
    }

    static void ensureCommitSpace(long usableBytes, long copiedBytes) throws IOException {
        if (copiedBytes < 0 || copiedBytes > MAX_BYTES
                || usableBytes < copiedBytes + RESERVE_BYTES) {
            throw new IOException("Insufficient storage for audio import");
        }
    }

    int cleanupPendingImports() {
        synchronized (FILE_LOCK) {
            if (!directory.isDirectory()) return 0;
            File[] files = directory.listFiles();
            if (files == null) return 0;
            int deleted = 0;
            for (File file : files) {
                if (!isPendingImport(file) || ACTIVE_PENDING_FILES.contains(file)) continue;
                if (file.isFile() && file.delete()) deleted++;
            }
            return deleted;
        }
    }

    static UUID enqueueImport(Context context, String storageKey, Uri uri) {
        return enqueueImport(context, storageKey, uri, null);
    }

    static UUID enqueueImport(Context context, String storageKey, Uri uri,
                              @Nullable EnqueueCallback callback) {
        requireStorageKey(storageKey);
        Data input = new Data.Builder()
                .putString(KEY_STORAGE_KEY, storageKey)
                .putString(KEY_URI, uri.toString())
                .build();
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

    private void ensureDirectory() throws IOException {
        synchronized (FILE_LOCK) {
            if (!directory.isDirectory() && !directory.mkdirs()) {
                throw new IOException("Cannot create audio directory");
            }
        }
    }

    private File createPendingFile() throws IOException {
        synchronized (FILE_LOCK) {
            File pending = File.createTempFile(PENDING_PREFIX, AUDIO_SUFFIX, directory);
            ACTIVE_PENDING_FILES.add(pending);
            return pending;
        }
    }

    private static void releasePendingFile(File pending) {
        synchronized (FILE_LOCK) {
            ACTIVE_PENDING_FILES.remove(pending);
            pending.delete();
        }
    }

    private static boolean isPendingImport(File file) {
        String name = file.getName();
        if (!name.startsWith(PENDING_PREFIX) || !name.endsWith(AUDIO_SUFFIX)) return false;
        int tokenEnd = name.length() - AUDIO_SUFFIX.length();
        if (tokenEnd <= PENDING_PREFIX.length()
                || tokenEnd - PENDING_PREFIX.length() > MAX_PENDING_TOKEN_LENGTH) {
            return false;
        }
        for (int index = PENDING_PREFIX.length(); index < tokenEnd; index++) {
            if (!Character.isDigit(name.charAt(index))) return false;
        }
        return true;
    }

    private long declaredSourceSize(Uri uri) {
        ContentResolver resolver = context.getContentResolver();
        try (android.content.res.AssetFileDescriptor descriptor =
                     resolver.openAssetFileDescriptor(uri, "r")) {
            if (descriptor != null && descriptor.getLength() >= 0) {
                return descriptor.getLength();
            }
        } catch (IOException | SecurityException ignored) {}

        try (Cursor cursor = resolver.query(
                uri, new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int column = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (column >= 0 && !cursor.isNull(column)) return cursor.getLong(column);
            }
        } catch (RuntimeException ignored) {}
        return -1;
    }

    private long copyRecording(Uri uri, File pending) throws IOException {
        long copied = 0;
        try (InputStream input = context.getContentResolver().openInputStream(uri)) {
            if (input == null) throw new IOException("Missing audio");
            try (BufferedInputStream buffered =
                         new BufferedInputStream(input, BUFFER_SIZE);
                 BufferedOutputStream output =
                         new BufferedOutputStream(new FileOutputStream(pending), BUFFER_SIZE)) {
                byte[] buffer = new byte[BUFFER_SIZE];
                int count;
                while ((count = buffered.read(buffer)) != -1) {
                    if (Thread.currentThread().isInterrupted()) {
                        throw new IOException("Cancelled");
                    }
                    copied += count;
                    if (copied > MAX_BYTES) throw new IOException("Audio too large");
                    output.write(buffer, 0, count);
                }
            }
        }
        return copied;
    }

    private void commitRecording(String storageKey, File pending) throws IOException {
        synchronized (FILE_LOCK) {
            AtomicFile destination = new AtomicFile(
                    new File(directory, storageKey + AUDIO_SUFFIX));
            repairAtomicFile(destination.getBaseFile());
            ensureCommitSpace(directory.getUsableSpace(), pending.length());

            FileOutputStream output = null;
            try (InputStream input =
                         new BufferedInputStream(new FileInputStream(pending), BUFFER_SIZE)) {
                output = destination.startWrite();
                byte[] buffer = new byte[BUFFER_SIZE];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (Thread.currentThread().isInterrupted()) {
                        throw new IOException("Cancelled");
                    }
                    output.write(buffer, 0, count);
                }
                destination.finishWrite(output);
                output = null;
            } catch (IOException | RuntimeException exception) {
                if (output != null) destination.failWrite(output);
                throw exception;
            }
        }
    }

    private static void validate(File file) throws IOException {
        MediaMetadataRetriever metadata = new MediaMetadataRetriever();
        try {
            metadata.setDataSource(file.getAbsolutePath());
            String durationValue = metadata.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (durationValue == null) throw new IOException("Invalid audio duration");
            long duration = Long.parseLong(durationValue);
            if (duration <= 0 || duration > MAX_DURATION_MS
                    || !"yes".equals(metadata.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))) {
                throw new IOException("Invalid audio duration or stream");
            }
        } catch (RuntimeException exception) {
            throw new IOException("Unsupported audio", exception);
        } finally {
            metadata.release();
        }
    }

    private static String sha256Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder name = new StringBuilder(digest.length * 2);
            for (byte item : digest) {
                name.append(Character.forDigit((item >> 4) & 15, 16));
                name.append(Character.forDigit(item & 15, 16));
            }
            return name.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static void requireStorageKey(String storageKey) {
        if (storageKey == null || storageKey.length() != STORAGE_KEY_LENGTH) {
            throw new IllegalArgumentException("Invalid recording storage key");
        }
        for (int index = 0; index < storageKey.length(); index++) {
            char value = storageKey.charAt(index);
            if (!((value >= '0' && value <= '9') || (value >= 'a' && value <= 'f'))) {
                throw new IllegalArgumentException("Invalid recording storage key");
            }
        }
    }

    /**
     * WorkManager owns the selected URI until the copy and validation finish. The Activity only
     * observes the durable work ID and never consumes the URI itself.
     */
    public static final class ImportWorker extends Worker {
        public ImportWorker(@NonNull Context context, @NonNull WorkerParameters parameters) {
            super(context, parameters);
        }

        @NonNull
        @Override
        public Result doWork() {
            Context context = getApplicationContext();
            String storageKey = getInputData().getString(KEY_STORAGE_KEY);
            String uriValue = getInputData().getString(KEY_URI);
            if (storageKey == null || uriValue == null) {
                TaishanActivity.recordImportResult(context, true, getId(), false);
                return Result.failure();
            }
            Uri uri = Uri.parse(uriValue);
            boolean success = false;
            try {
                new TaishanRecordingStore(context).importRecording(storageKey, uri);
                success = true;
                return Result.success();
            } catch (Exception exception) {
                TaishanActivity.logImportFailure("recording_import", exception);
                return Result.failure();
            } finally {
                TaishanActivity.recordImportResult(context, true, getId(), success);
                TaishanActivity.releaseImportUriPermission(context, uri);
                TaishanActivity.notifyImportFinished(context, true, success);
            }
        }
    }
}
