package com.mola.cmd.proxy.app.acp.memory;

import com.mola.cmd.proxy.app.acp.AcpRobotParam;
import com.mola.cmd.proxy.app.acp.memory.model.MemoryConfig;
import com.mola.cmd.proxy.app.acp.memory.model.MemoryEntry;
import com.mola.cmd.proxy.app.acp.memory.model.MemoryIndex;
import com.mola.cmd.proxy.app.acp.memory.prompt.DreamPromptTemplate;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class MemoryDreamerAdmissionTest {
    @Rule public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void addsRelatedMemoriesOutsideTheRotationToTheSamePrompt() {
        MemoryIndex index = new MemoryIndex();
        MemoryEntry first = memory("current", "Gateway runtime Netty");
        MemoryEntry second = memory("related", "Gateway runtime routing");
        index.getMemories().add(first);
        index.getMemories().add(second);
        for (int i = 2; i < 40; i++) {
            index.getMemories().add(memory("seed-" + i, "inventory"));
        }
        MemoryEntry old = memory("old", "Gateway runtime Jetty");
        MemoryEntry unrelated = memory("unrelated", "orchard");
        MemoryEntry pinned = memory("pinned", "Gateway runtime policy");
        pinned.setRetention("PINNED");
        index.getMemories().add(old);
        index.getMemories().add(unrelated);
        index.getMemories().add(pinned);

        MemoryFileStore store = new MemoryFileStore(temporaryFolder.getRoot().getAbsolutePath()) {
            @Override
            public Map<String, String> loadAllDetails(String workspacePath, MemoryIndex candidates) {
                Map<String, String> details = new HashMap<>();
                for (MemoryEntry entry : candidates.getMemories()) {
                    details.put(entry.getId(), entry.getId() + " detail");
                }
                return details;
            }
        };
        MemoryDreamer dreamer = new MemoryDreamer(new MemoryConfig(), store, new AcpRobotParam());
        Map<String, String> details;
        try {
            details = dreamer.prepareDreamBatch("workspace", index, LocalDate.ofEpochDay(0));
        } finally {
            dreamer.shutdownNow();
        }

        assertEquals(42, index.getMemories().size());
        assertEquals(first, index.getMemories().get(0));
        assertEquals(second, index.getMemories().get(1));
        assertEquals(1, index.getMemories().stream().filter(old::equals).count());
        assertFalse(index.getMemories().contains(unrelated));
        assertTrue(index.getMemories().contains(pinned));
        String prompt = DreamPromptTemplate.build(index, details);
        assertTrue(prompt.contains("## 本轮记忆（共 42 条）"));
        assertTrue(prompt.contains("current detail"));
        assertTrue(prompt.contains("old detail"));
        assertTrue(prompt.contains("- pinned: true"));
    }

    private static MemoryEntry memory(String id, String title) {
        MemoryEntry entry = new MemoryEntry();
        entry.setId(id);
        entry.setTitle(title);
        entry.setSummary(title);
        return entry;
    }

    @Test
    public void oneScopeCannotStartTwoDreamsEvenAcrossManagers() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        String baseDir = temporaryFolder.getRoot().getAbsolutePath();
        MemoryFileStore blockedStore = new MemoryFileStore(baseDir) {
            @Override public MemoryIndex loadIndex(String workspacePath) {
                entered.countDown();
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("timed out");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
                return new MemoryIndex();
            }
        };
        MemoryDreamer first = new MemoryDreamer(new MemoryConfig(), blockedStore, new AcpRobotParam());
        MemoryDreamer second = new MemoryDreamer(new MemoryConfig(),
                new MemoryFileStore(baseDir), new AcpRobotParam());
        String workspace = temporaryFolder.newFolder("workspace").getAbsolutePath();
        try {
            assertTrue(first.submitDream(workspace));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertTrue(second.isDreaming(workspace));
            assertFalse(second.submitDream(workspace));
        } finally {
            release.countDown();
            first.shutdownNow();
            second.shutdownNow();
        }
    }
}
