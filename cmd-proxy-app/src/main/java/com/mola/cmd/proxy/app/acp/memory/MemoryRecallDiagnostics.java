package com.mola.cmd.proxy.app.acp.memory;

import com.mola.cmd.proxy.app.acp.acpclient.MemoryPromptState;
import com.mola.cmd.proxy.app.acp.memory.model.MemoryEntry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Request-local, debug only. Never include prompts, paths, titles or memory text. */
final class MemoryRecallDiagnostics {
    private static final Logger LOG = LoggerFactory.getLogger(MemoryRecallDiagnostics.class);
    private final long started = System.nanoTime();
    int candidates;

    void score(MemoryEntry e, double score, boolean related, boolean fallback) {
        if (LOG.isDebugEnabled()) LOG.debug("MemoryRecall id={} score={} associated={} fallback={}",
                e.getId(), score, related, fallback);
    }

    void decision(MemoryEntry e, String reason) {
        LOG.debug("MemoryRecall id={} decision={}", e.getId(), reason);
    }

    void finish(MemoryPromptState state, int count, int cost) {
        if (LOG.isDebugEnabled()) LOG.debug("MemoryRecall mode={} inherited={} candidates={} shown={} tokens={} micros={}",
                state.mode(), !state.inherited().isEmpty(), candidates, count, cost, (System.nanoTime()-started)/1000);
    }
}
