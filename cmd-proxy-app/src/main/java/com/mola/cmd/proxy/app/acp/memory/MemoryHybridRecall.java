package com.mola.cmd.proxy.app.acp.memory;

import com.mola.cmd.proxy.app.acp.memory.model.MemoryEntry;
import java.util.*;
import java.util.stream.Collectors;

final class MemoryHybridRecall {
    private static final int RANK_CONSTANT = 60;
    final List<MemoryEntry> ranked;
    final Map<String, Integer> textRanks;
    final Map<String, Integer> vectorRanks;

    MemoryHybridRecall(List<MemoryEntry> baseline, Set<MemoryEntry> textMatches, Set<MemoryEntry> exact,
                       MemoryVectors.Result vectors, int limit) {
        int window = limit * 2;
        List<MemoryEntry> lexical = baseline.stream().filter(textMatches::contains)
                .limit(window).collect(Collectors.toList());
        textRanks = ranks(lexical);
        vectorRanks = ranks(baseline.stream().filter(e -> vectors.scores.containsKey(e.getId()))
                .sorted(Comparator.<MemoryEntry>comparingDouble(e -> vectors.scores.get(e.getId())).reversed()
                        .thenComparing(MemoryRetriever.ASSOCIATION_TIE_BREAKER))
                .limit(window).collect(Collectors.toList()));
        ranked = new ArrayList<>(baseline);
        if (vectorRanks.isEmpty()) return;
        // Follow-up injection stays within the existing text eligibility gates until
        // an embedding-only threshold has been calibrated on real queries.
        Map<String, Integer> baselineRanks = ranks(baseline);
        ranked.sort(Comparator.<MemoryEntry, Boolean>comparing(exact::contains).reversed()
                .thenComparing(Comparator.<MemoryEntry>comparingDouble(entry -> score(entry, vectors.weight)).reversed())
                .thenComparingInt(entry -> baselineRanks.get(entry.getId())));
    }

    private double score(MemoryEntry entry, int weight) {
        Integer lexical = textRanks.get(entry.getId());
        Integer vector = vectorRanks.get(entry.getId());
        return (lexical == null ? 0 : (100.0 - weight) / (RANK_CONSTANT + lexical))
                + (vector == null ? 0 : (double) weight / (RANK_CONSTANT + vector));
    }

    private static Map<String, Integer> ranks(List<MemoryEntry> entries) {
        Map<String, Integer> ranks = new HashMap<>();
        for (int i = 0; i < entries.size(); i++) ranks.put(entries.get(i).getId(), i + 1);
        return ranks;
    }
}
