package com.mola.cmd.proxy.app.acp.memory;

import com.mola.cmd.proxy.app.acp.memory.model.MemoryEntry;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** Rebuildable per-scope index. Only active index rows participate, never archived files. */
final class MemoryAssociations {
    private final Map<String, List<MemoryEntry>> bySession = new HashMap<>();
    private final Map<String, Sources> byId = new HashMap<>();

    private static final class Sources {
        final String version;
        final List<String> refs;
        Sources(String version, List<String> refs) {
            this.version = version;
            this.refs = refs;
        }
    }

    MemoryAssociations(MemoryFileStore store, Path index, List<MemoryEntry> entries, MemoryAssociations previous) {
        Path root = index.getParent().resolve("memories").toAbsolutePath().normalize();
        if (Files.isSymbolicLink(root)) return;
        for (MemoryEntry entry : entries) {
            if (entry.getFile() == null) continue;
            String version = entry.getFile() + "/" + entry.getRevision() + "/" + entry.getUpdatedAt();
            Sources sources = previous == null ? null : previous.byId.get(entry.getId());
            if (sources == null || !sources.version.equals(version)) {
                try {
                    Path path = Paths.get(entry.getFile()).toAbsolutePath().normalize();
                    if (!root.equals(path.getParent()) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) continue;
                    sources = new Sources(version, store.readSessionRefs(entry));
                } catch (IOException | InvalidPathException invalid) {
                    // A malformed legacy header must not disable keyword retrieval.
                    continue;
                }
            }
            byId.put(entry.getId(), sources);
            for (String ref : sources.refs)
                bySession.computeIfAbsent(ref, ignored -> new ArrayList<>()).add(entry);
        }
    }

    private List<String> refs(MemoryEntry entry) {
        Sources sources = byId.get(entry.getId());
        return sources == null ? Collections.emptyList() : sources.refs;
    }

    boolean currentOnly(MemoryEntry entry, String current) {
        List<String> sources = refs(entry);
        return current != null && sources.size() == 1 && current.equals(sources.get(0));
    }

    /** One hop only. Broad historical sessions need corroboration from multiple hits. */
    List<MemoryEntry> related(List<MemoryEntry> direct, String current, Set<MemoryEntry> eligible) {
        Map<MemoryEntry, Double> scores = new HashMap<>();
        for (int i = 0; i < Math.min(3, direct.size()); i++) {
            for (String ref : refs(direct.get(i))) {
                if (ref.equals(current)) continue;
                List<MemoryEntry> group = bySession.get(ref);
                if (group.size() < 2) continue;
                for (MemoryEntry related : group) {
                    if (related != direct.get(i) && eligible.contains(related)) {
                        scores.merge(related, 1.0 / (group.size() - 1), Double::sum);
                    }
                }
            }
        }
        List<MemoryEntry> result = new ArrayList<>();
        scores.forEach((entry, score) -> { if (score >= 1.0 / 3) result.add(entry); });
        result.sort(Comparator.<MemoryEntry>comparingDouble(scores::get).reversed()
                .thenComparing(MemoryRetriever.ASSOCIATION_TIE_BREAKER));
        return result.subList(0, Math.min(3, result.size()));
    }
}
