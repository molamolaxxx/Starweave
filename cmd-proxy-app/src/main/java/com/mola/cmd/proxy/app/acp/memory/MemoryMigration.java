package com.mola.cmd.proxy.app.acp.memory;

import com.google.gson.*;
import com.mola.starweave.sdk.sync.ResourceFiles;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;

/** Records historical files without making unverified or forgotten material searchable. */
final class MemoryMigration {
    private MemoryMigration() {}

    static void inventory(Path root, JsonArray entries) throws IOException {
        Set<String> active = new HashSet<>();
        for (JsonElement element : entries) {
            JsonElement file = element.getAsJsonObject().get("file");
            if (file != null && !file.isJsonNull()) active.add(Paths.get(file.getAsString()).getFileName().toString());
        }
        JsonArray inventory = new JsonArray();
        for (String folder : Arrays.asList("archive", "memories")) {
            Path directory = root.resolve(folder);
            if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) continue;
            try (Stream<Path> files = Files.list(directory)) {
                files.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                        .filter(p -> p.toString().endsWith(".md")).sorted().forEach(p -> {
                    String name = p.getFileName().toString();
                    if (folder.equals("memories") && active.contains(name)) return;
                    JsonObject item = new JsonObject();
                    item.addProperty("path", folder + "/" + name);
                    item.addProperty("status", folder.equals("archive") ? "UNVERIFIED" : "ORPHAN");
                    inventory.add(item);
                });
            }
        }
        ResourceFiles.write(root.resolve("ARCHIVE_INDEX.json"), inventory.toString().getBytes(StandardCharsets.UTF_8));
    }

    // Only an exact copy of the last committed index may be restored automatically.
    // Never restore an older generation that might contain a deleted memory.
    static void checkpoint(Path index) throws IOException {
        if (Files.notExists(index)) return;
        byte[] content = Files.readAllBytes(index);
        Path backup = index.resolveSibling("backups");
        ResourceFiles.write(backup.resolve("current.json"), content);
        ResourceFiles.write(backup.resolve("current.sha256"), ResourceFiles.hash(content).getBytes(StandardCharsets.UTF_8));
    }

    static byte[] verifiedBackup(Path index) throws IOException {
        Path backup = index.resolveSibling("backups");
        byte[] content = Files.readAllBytes(backup.resolve("current.json"));
        String hash = new String(Files.readAllBytes(backup.resolve("current.sha256")), StandardCharsets.UTF_8);
        if (!ResourceFiles.hash(content).equals(hash)) throw new IOException("Invalid memory checkpoint");
        return content;
    }

    static void invalidate(Path path) throws IOException {
        Files.deleteIfExists(path.resolveSibling("backups").resolve("current.sha256"));
    }
}
