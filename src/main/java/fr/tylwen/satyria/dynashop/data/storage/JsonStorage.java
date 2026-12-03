/*
 * ShopGUI+ DynaShop - Dynamic Economy Addon for Minecraft
 * Copyright (C) 2025 Tylwen
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published
 * by the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package fr.tylwen.satyria.dynashop.data.storage;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.JsonWriter;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.Reader;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ConcurrentHashMap;

/**
 * JSON file helpers shared by the FLATFILE storage.
 * <ul>
 *   <li>Writes are atomic: unique temporary sibling, flushed to disk, then moved over the target.</li>
 *   <li>Two saves of the same file never interleave (one lock per target file).</li>
 *   <li>An unreadable file is copied to {@code <name>.corrupt-<timestamp>} before the error is reported, so it is
 *       never silently replaced by empty data.</li>
 * </ul>
 */
public class JsonStorage {
    private static final Gson gson = createGson();
    private static final ConcurrentHashMap<String, Object> FILE_LOCKS = new ConcurrentHashMap<>();
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private static Gson createGson() {
        return new GsonBuilder()
            .setPrettyPrinting()
            .registerTypeAdapter(LocalDateTime.class, new LocalDateTimeAdapter())
            .create();
    }

    /** Serializes {@code data} to JSON. Call it while holding whatever lock protects {@code data}. */
    public static String toJson(Object data) {
        return gson.toJson(data);
    }

    /** Writes {@code data} as UTF-8 JSON, atomically. */
    public static <T> void saveToFile(File file, T data) throws IOException {
        writeAtomically(file, toJson(data).getBytes(StandardCharsets.UTF_8));
    }

    /** Atomically replaces {@code file} with {@code bytes}. */
    public static void writeAtomically(File file, byte[] bytes) throws IOException {
        writeAtomically(file, out -> out.write(bytes));
    }

    /** Body of an atomic write: writes to the given stream, without closing it. */
    @FunctionalInterface
    public interface StreamWriter {
        void write(OutputStream out) throws IOException;
    }

    /**
     * Atomically replaces {@code file} with what {@code body} writes. Uses a plain {@link FileOutputStream}, which,
     * unlike NIO channels, is not closed when the writing thread is interrupted (e.g. during server shutdown).
     */
    public static void writeAtomically(File file, StreamWriter body) throws IOException {
        File target = file.getAbsoluteFile();
        File parent = target.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        Object lock = FILE_LOCKS.computeIfAbsent(target.getPath(), k -> new Object());
        synchronized (lock) {
            Path tmp = Files.createTempFile(parent.toPath(), target.getName() + ".", ".tmp");
            boolean moved = false;
            try {
                try (FileOutputStream fos = new FileOutputStream(tmp.toFile())) {
                    BufferedOutputStream buffered = new BufferedOutputStream(fos, 1 << 16);
                    body.write(buffered);
                    buffered.flush();
                    fos.getFD().sync();
                }
                try {
                    Files.move(tmp, target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(tmp, target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
                moved = true;
            } finally {
                if (!moved) {
                    try {
                        Files.deleteIfExists(tmp);
                    } catch (IOException ignored) {
                        // best effort
                    }
                }
            }
        }
    }

    /**
     * Reads a JSON file. Returns {@code defaultValue} if the file does not exist or contains JSON {@code null}.
     * If the file exists but cannot be read or parsed, a copy is kept as {@code <name>.corrupt-<timestamp>} and an
     * {@link IOException} is thrown, so callers never silently treat real data as empty.
     */
    public static <T> T loadFromFile(File file, Type type, T defaultValue) throws IOException {
        if (!file.exists()) return defaultValue;
        try (Reader reader = Files.newBufferedReader(file.toPath(), StandardCharsets.UTF_8)) {
            T data = gson.fromJson(reader, type);
            return data != null ? data : defaultValue;
        } catch (RuntimeException | IOException e) {
            File copy = backupCorrupt(file);
            throw new IOException("Unreadable file " + file.getName()
                + (copy != null ? " (copy kept as " + copy.getName() + ")" : "") + ": " + e.getMessage(), e);
        }
    }

    /** Copies an unreadable file to {@code <name>.corrupt-<timestamp>}. Returns the copy, or null on failure. */
    public static File backupCorrupt(File file) {
        if (file == null || !file.exists()) return null;
        File copy = new File(file.getAbsoluteFile().getParentFile(),
            file.getName() + ".corrupt-" + LocalDateTime.now().format(STAMP));
        try {
            Files.copy(file.toPath(), copy.toPath(), StandardCopyOption.REPLACE_EXISTING);
            return copy;
        } catch (IOException e) {
            return null;
        }
    }

    /** Serializes {@link LocalDateTime} as ISO-8601 local date-time. */
    private static class LocalDateTimeAdapter extends TypeAdapter<LocalDateTime> {
        private static final DateTimeFormatter formatter = DateTimeFormatter.ISO_LOCAL_DATE_TIME;

        @Override
        public void write(JsonWriter out, LocalDateTime value) throws IOException {
            if (value == null) {
                out.nullValue();
            } else {
                out.value(formatter.format(value));
            }
        }

        @Override
        public LocalDateTime read(JsonReader in) throws IOException {
            if (in.peek() == JsonToken.NULL) {
                in.nextNull();
                return null;
            }
            String dateString = in.nextString();
            if (dateString == null || dateString.isEmpty()) {
                return null;
            }
            return LocalDateTime.parse(dateString, formatter);
        }
    }
}
