package com.mola.cmd.proxy.app.acp.memory;

import com.mola.cmd.proxy.app.acp.memory.model.MemoryEntry;
import com.mola.cmd.proxy.app.acp.memory.model.MemoryIndex;
import com.mola.cmd.proxy.app.acp.acpclient.MemoryPromptState;
import java.util.*;
import java.util.stream.Collectors;

/** Scope-local inverted index. A query never includes previous harness output. */
final class MemoryRetriever {
    private final MemoryTokenizer tokenizer;
    private final Map<String, Map<MemoryEntry, Integer>> postings = new HashMap<>();
    static final Comparator<MemoryEntry> ASSOCIATION_TIE_BREAKER = Comparator.comparingInt(MemoryEntry::getImportance).reversed()
            .thenComparing(Comparator.comparingInt(MemoryEntry::getAccessCount).reversed())
            .thenComparing(MemoryEntry::getUpdatedAt, Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparing(MemoryEntry::getId);
    private final List<MemoryEntry> entries;

    MemoryRetriever(MemoryIndex index) {
        entries = index.getMemories();
        tokenizer = new MemoryTokenizer(entries);
        for (MemoryEntry e : entries) {
            add(e, e.getTitle(), 5);
            if (e.getTags() != null) for (String tag : e.getTags()) add(e, tag, 4);
            add(e, e.getSummary(), 2);
        }
    }

    private void add(MemoryEntry entry, String value, int weight) {
        for (String term : tokenizer.terms(value).keySet())
            postings.computeIfAbsent(term, k -> new HashMap<>()).merge(entry, weight, Math::max);
    }

    private static final class Match {
        double score;
        int specific;
        int weak;
        boolean title;
        boolean acronym;
        boolean identifier;
        boolean rareTerm;
        boolean titleEvidence;
        int informative;
        int termCount;
        boolean fallback;
        boolean exact;
        boolean related;

        boolean eligible() {
            return exact || identifier || rareTerm || fallback || specific >= 2 || (specific > 0 && title)
                    || (acronym && weak >= 2) || weak >= 3;
        }
    }

    private Map<MemoryEntry, Match> match(String query) {
        Map<MemoryEntry, Match> hits = new HashMap<>();
        Map<String, Double> terms = tokenizer.terms(query);
        terms.forEach((term, quality) -> {
            Map<MemoryEntry, Integer> rows = postings.get(term);
            if (rows == null) return;
            boolean common = MemoryTokenizer.general(term);
            boolean fallback = quality < .5;
            boolean technical = !MemoryTokenizer.han(term) && quality == 1 && !common
                    && (term.length() >= 5 || term.indexOf('/') >= 0);
            double idf = Math.log1p((entries.size() + 1.0) / (rows.size() + 1.0));
            double weight = quality * idf * (common ? .2 : 1);
            rows.forEach((entry, field) -> {
                Match m = hits.computeIfAbsent(entry, ignored -> new Match());
                m.score += field * weight;
                m.termCount++;
                m.titleEvidence |= field == 5;
                if (common) return;
                if (MemoryTokenizer.han(term)) m.informative++;
                if (fallback) {
                    if (field >= 4 && MemoryTokenizer.han(term)) m.weak++;
                    return;
                }
                // A term may occur in both a tag and the summary. The posting stores
                // only the strongest field, so rarity must not depend on its weight.
                if (MemoryTokenizer.han(term) && rows.size() <= Math.max(1, entries.size() / 25)) {
                    m.rareTerm = true;
                }
                m.specific++;
                m.title |= field == 5;
                // Short protocol names such as SSE need corroborating title or tag fragments.
                m.acronym |= field >= 4 && !MemoryTokenizer.han(term) && term.length() >= 2;
                m.identifier |= technical;
                if (technical && term.equalsIgnoreCase(query.trim())) m.exact = true;
            });
        });
        String text = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        hits.forEach((entry, m) -> {
            String title = entry.getTitle() == null ? "" : entry.getTitle().toLowerCase(Locale.ROOT);
            boolean titleMatch = title.length() >= 2 && !MemoryTokenizer.general(title) && text.contains(title);
            boolean phrase = text.length() >= 2 && !MemoryTokenizer.general(text) && title.contains(text);
            boolean tag = entry.getTags() != null && entry.getTags().stream().anyMatch(t ->
                    t != null && t.length() >= 2 && !MemoryTokenizer.general(t.toLowerCase(Locale.ROOT))
                            && text.equalsIgnoreCase(t));
            if (titleMatch || phrase || tag) {
                m.exact = true;
                m.score += titleMatch ? 12 : 5;
            }
            // Multiple distinct informative matches outrank an incidental tool or project name.
            m.score *= 1 + Math.min(4, Math.max(0, m.specific - 1)) * .2;
            m.score *= 1 + entry.getImportance() / 1000.0 + Math.min(10,entry.getAccessCount()) * .005;
        });
        return hits;
    }

    private Comparator<MemoryEntry> order(Map<MemoryEntry, Match> hits) {
        return Comparator.<MemoryEntry>comparingDouble(e -> hits.get(e).score).reversed()
                .thenComparing(ASSOCIATION_TIE_BREAKER);
    }

    // Explicit searches remain exhaustive even when automatic injection would abstain.
    List<MemoryEntry> search(String query, int limit) {
        Map<MemoryEntry, Match> hits = match(query);
        return hits.keySet().stream().sorted(order(hits)).limit(Math.max(0, limit)).collect(Collectors.toList());
    }

    void textEvidence(String query, Set<MemoryEntry> matches, Set<MemoryEntry> exact) {
        match(query).forEach((entry, hit) -> {
            matches.add(entry);
            if (hit.exact) exact.add(entry);
        });
    }

    List<MemoryEntry> relatedTo(List<MemoryEntry> seeds, int limit) {
        Set<String> seedIds = seeds.stream().map(MemoryEntry::getId).collect(Collectors.toSet());
        Map<MemoryEntry, Match> strongestMatches = new HashMap<>();
        for (MemoryEntry seed : seeds) {
            StringJoiner query = new StringJoiner(" ");
            if (seed.getTitle() != null) query.add(seed.getTitle());
            if (seed.getTags() != null) seed.getTags().stream().filter(Objects::nonNull).forEach(query::add);
            if (seed.getSummary() != null) query.add(seed.getSummary());
            Map<MemoryEntry, Match> hits = match(query.toString());
            hits.keySet().stream()
                    .filter(entry -> !seedIds.contains(entry.getId()) && hits.get(entry).eligible())
                    .sorted(order(hits))
                    .limit(2)
                    .forEach(entry -> strongestMatches.merge(entry, hits.get(entry),
                            (previous, current) -> previous.score >= current.score ? previous : current));
        }
        return strongestMatches.keySet().stream()
                .sorted(order(strongestMatches))
                .limit(limit)
                .collect(Collectors.toList());
    }

    List<MemoryEntry> rank(String query, MemoryAssociations associations, MemoryPromptState state,
                           boolean first, MemoryRecallDiagnostics trace) {
        Map<MemoryEntry, Match> hits = match(query);
        if (first) {
            // Missing lexical matches have score zero. Rank the entire active scope,
            // including zero-score rows, with deterministic priority tie breaking.
            for (MemoryEntry e : entries) {
                if (!e.isPinned()) hits.computeIfAbsent(e, ignored -> new Match());
            }
            trace.candidates = hits.size();
            return entries.stream().filter(e -> !e.isPinned()).sorted(order(hits))
                    .peek(e -> trace.score(e, hits.get(e).score, false, false))
                    .collect(Collectors.toList());
        }
        trace.candidates = hits.size();
        if (!state.inherited().isEmpty() && !state.inherited().equals(query)) {
            Map<MemoryEntry, Match> context = match(state.inherited());
            hits.forEach((entry, hit) -> {
                Match prior = context.get(entry);
                if (prior != null && prior.eligible()) hit.score *= 1.1;
            });
        }
        List<MemoryEntry> candidates = hits.keySet().stream()
                .filter(e -> !e.isPinned())
                .filter(e -> !state.suppressCurrent() || !associations.currentOnly(e, state.reference()))
                .collect(Collectors.toList());
        // One weak candidate at most. Never backfill after version or budget filtering.
        if (candidates.stream().noneMatch(e -> hits.get(e).eligible())) {
            candidates.stream().filter(e -> {
                Match m = hits.get(e);
                return (m.specific > 0 && m.informative >= 2)
                        || (m.titleEvidence && m.termCount >= 2 && m.informative >= 1);
            }).min(order(hits)).ifPresent(e -> hits.get(e).fallback = true);
        }
        List<MemoryEntry> direct = candidates.stream().filter(e -> hits.get(e).eligible())
                .sorted(order(hits)).collect(Collectors.toList());
        double best = direct.isEmpty() ? 0 : hits.get(direct.get(0)).score;
        // No score floor on manual search. For injection, do not fill slots left
        // by seen entries with a long tail of weak matches.
        // A short query has little room for multiple intents. A long issue report
        // may mention several independent failures with different vocabulary.
        int length = query == null ? 0 : query.length();
        double fraction = length <= 24 ? .65 : length <= 80 ? .43 : .30;
        if (state.mode() == MemoryPromptState.Mode.INCREMENTAL) {
            fraction = length <= 24 ? .55 : length <= 80 ? .38 : .25;
        }
        double floor = best * fraction;
        List<MemoryEntry> seeds = direct.stream().filter(e -> hits.get(e).score >= best * .5)
                .limit(3).collect(Collectors.toList());
        for (MemoryEntry sibling : associations.related(seeds, state.reference(), new HashSet<>(direct))) {
            Match m = hits.get(sibling);
            if (m != null && m.eligible()) {
                m.related = true;
                m.score *= 1.08;
            }
        }
        List<MemoryEntry> ranked = new ArrayList<>();
        hits.forEach((e,m) -> {
            if (e.isPinned()) return;
            if (m.eligible() && (m.exact || m.score >= floor)) {
                ranked.add(e);
                trace.score(e, m.score, m.related, m.fallback);
            } else {
                trace.decision(e, m.specific == 0 && m.weak == 0 ? "COMMON_TERMS_ONLY" : "LOW_RELEVANCE");
            }
        });
        ranked.sort(order(hits));
        return ranked;
    }

    static List<MemoryEntry> candidates(MemoryIndex index, String history, int limit) {
        if (index.getMemories().size() <= limit) return index.getMemories();
        return new MemoryRetriever(index).search(history, limit);
    }
}
