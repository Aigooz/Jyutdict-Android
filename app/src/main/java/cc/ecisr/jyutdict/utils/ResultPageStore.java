package cc.ecisr.jyutdict.utils;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Persists a large result across process recreation without treating it as
 * disposable HTTP cache. Files are excluded from backup and trimmed oldest-first.
 */
public final class ResultPageStore {
    private static final String DIRECTORY = "result-pages";
    private static final long MAX_TOTAL_BYTES = 64L * 1024 * 1024;

    private ResultPageStore() {
    }

    public static String readAny(Context context, String key) {
        File file = fileFor(context, key);
        if (!file.isFile()) return null;
        StringBuilder result = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                result.append(line).append('\n');
            }
            return result.toString();
        } catch (IOException exception) {
            return null;
        }
    }

    public static boolean write(Context context, String key, String value) {
        File directory = directoryFor(context);
        if (!directory.isDirectory() && !directory.mkdirs()) return false;
        File target = fileFor(context, key);
        File temporary = new File(directory,
                target.getName() + ".tmp-" + System.nanoTime());
        try (FileOutputStream output = new FileOutputStream(temporary);
             OutputStreamWriter writer = new OutputStreamWriter(output, StandardCharsets.UTF_8)) {
            writer.write(value == null ? "" : value);
            writer.flush();
            output.getFD().sync();
        } catch (IOException exception) {
            temporary.delete();
            return false;
        }
        if (target.exists() && !target.delete()) {
            temporary.delete();
            return false;
        }
        boolean stored = temporary.renameTo(target);
        if (!stored) temporary.delete();
        trim(directory);
        return stored;
    }

    public static void remove(Context context, String key) {
        File file = fileFor(context, key);
        if (file.isFile()) file.delete();
    }

    private static void trim(File directory) {
        File[] files = directory.listFiles();
        if (files == null) return;
        List<File> survivors = new ArrayList<>();
        long total = 0;
        for (File file : files) {
            if (!file.isFile()) continue;
            survivors.add(file);
            total += file.length();
        }
        if (total <= MAX_TOTAL_BYTES) return;
        Collections.sort(survivors, (left, right) ->
                Long.compare(left.lastModified(), right.lastModified()));
        for (File file : survivors) {
            if (total <= MAX_TOTAL_BYTES) break;
            long size = file.length();
            if (file.delete()) total -= size;
        }
    }

    private static File directoryFor(Context context) {
        return new File(context.getFilesDir(), DIRECTORY);
    }

    private static File fileFor(Context context, String key) {
        return new File(directoryFor(context), digest(key) + ".txt");
    }

    private static String digest(String key) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256")
                    .digest(String.valueOf(key).getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(bytes.length * 2);
            for (byte value : bytes) result.append(String.format("%02x", value & 0xff));
            return result.toString();
        } catch (NoSuchAlgorithmException exception) {
            return Integer.toHexString(String.valueOf(key).hashCode());
        }
    }
}
