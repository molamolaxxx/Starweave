package com.mola.cmd.proxy.app.acp.memory;

import com.mola.starweave.sdk.sync.ResourceFiles;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Undo log for multi-action batches. Removing the log commits the batch.
 * Caller holds the scope lock through all mutations, including recovery. */
final class MemoryBatch {
    private final Path root;
    private final Path journal;
    private final Properties before = new Properties();

    MemoryBatch(Path root) {
        this.root = root.toAbsolutePath().normalize();
        this.journal = this.root.resolve(".memory-batch.properties");
    }

    boolean pending() { return Files.exists(journal); }

    void remember(Path file) throws IOException {
        if (capture(file)) persist();
    }

    /** Record all paths before a bulk rename without rewriting the journal for every file. */
    void rememberAll(Collection<Path> files) throws IOException {
        for (Path file : files) capture(file);
        persist();
    }

    private boolean capture(Path file) throws IOException {
        String key = root.relativize(file.toAbsolutePath().normalize()).toString();
        if (before.containsKey(key)) return false;
        Path path = resolve(key);
        before.setProperty(key, Files.exists(path)
                ? Base64.getEncoder().encodeToString(Files.readAllBytes(path)) : "-");
        return true;
    }

    private void persist() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        before.store(bytes, "Memory batch rollback");
        ResourceFiles.write(journal, bytes.toByteArray());
    }

    private Path resolve(String key) throws IOException {
        Path path = root.resolve(key).normalize();
        if (!(path.equals(root.resolve("MEMORY_INDEX.json"))
                || (root.resolve("memories").equals(path.getParent()) && path.toString().endsWith(".md"))
                || (root.resolve("archive").equals(path.getParent())
                    && path.getFileName().toString().matches("[a-f0-9-]{36}-.+[.]md")))
                || Files.isSymbolicLink(path) || Files.isSymbolicLink(path.getParent()))
            throw new IOException("Invalid memory batch path");
        return path;
    }

    void recover() throws IOException {
        if (!pending()) return;
        Properties records = new Properties();
        try (InputStream stream = Files.newInputStream(journal)) { records.load(stream); }
        if (!records.containsKey("MEMORY_INDEX.json")) throw new IOException("Incomplete memory journal");
        for (String key : records.stringPropertyNames()) {
            Path path = resolve(key);
            String value = records.getProperty(key);
            if ("-".equals(value)) Files.deleteIfExists(path);
            else ResourceFiles.write(path, Base64.getDecoder().decode(value));
        }
        commit();
    }

    void commit() throws IOException { Files.delete(journal); }
}
