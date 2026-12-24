package com.mola.cmd.proxy.app.acp.memory;

import com.google.gson.*;
import com.mola.cmd.proxy.app.acp.acpclient.MemoryPromptState;
import com.mola.cmd.proxy.app.acp.memory.model.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.Assert.*;

public class MemoryUpgradeTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    private MemoryFileStore store;
    private final String ws = "sample";
    private Path index;
    private String base;

    @Before public void init() throws Exception {
        base = folder.getRoot().getAbsolutePath();
        store = new MemoryFileStore(base);
        index = Paths.get(store.getIndexPath(ws));
        Files.createDirectories(index.getParent().resolve("memories"));
    }

    private MemoryAction add(String title, boolean pin) {
        MemoryAction action = new MemoryAction();
        action.setAction(MemoryAction.ActionType.ADD);
        action.setType("project");
        action.setTitle(title);
        action.setSummary("有效结论 " + title);
        action.setDetail("正文 " + title);
        action.setPin(pin);
        return action;
    }

    @Test public void legacyIsReadOnlyUntilWriteEnabledAndMigrationIsIdempotent() throws Exception {
        Path orphan = index.resolveSibling("memories/未索引.md");
        Files.write(orphan, new byte[]{1});
        byte[] original = ("{\"version\":1,\"memories\":[{\"id\":\"m\",\"type\":\"feedback\","
                + "\"title\":\"界面\",\"accessCount\":7,\"relatedSkills\":[\"cmd-proxy\"]}]}").getBytes(StandardCharsets.UTF_8);
        Files.write(index, original);
        assertEquals(2, new MemoryFileStore(base,null,false).loadIndex(ws).getVersion());
        assertArrayEquals(original, Files.readAllBytes(index));
        assertFalse(Files.exists(index.resolveSibling("backups")));
        MemoryEntry e = store.loadIndex(ws).getMemories().get(0);
        assertEquals("PERSISTENT",e.getRetention());
        assertEquals(7,e.getAccessCount());
        assertEquals("cmd-proxy",e.getRelatedSkills().get(0));
        byte[] migrated = Files.readAllBytes(index);
        store.loadIndex(ws);
        assertArrayEquals(migrated, Files.readAllBytes(index));
        assertTrue(Files.exists(orphan));
        assertTrue(Files.exists(index.resolveSibling("ARCHIVE_INDEX.json")));
        try (DirectoryStream<Path> files = Files.newDirectoryStream(index.resolveSibling("backups"),"v1-*.json")) {
            assertArrayEquals(original,Files.readAllBytes(files.iterator().next()));
        }
    }

    @Test public void badIndexCannotBeOverwrittenAndLatestCheckpointExcludesDeleted() throws Exception {
        byte[] bad = "{".getBytes(StandardCharsets.UTF_8);
        Files.write(index,bad);
        try { store.saveIndex(ws,new MemoryIndex()); fail(); } catch (IllegalStateException expected) {}
        assertArrayEquals(bad,Files.readAllBytes(index));
        Files.delete(index);
        store.applyActions(ws,Arrays.asList(add("甲部署",false),add("乙部署",false)),new MemoryIndex(),10);
        String id = store.loadIndex(ws).getMemories().get(0).getId();
        assertTrue(store.deleteMemory(ws,id));
        Files.write(index,bad);
        List<MemoryEntry> restored = store.listMemories(ws);
        assertEquals(1,restored.size());
        assertNotEquals(id,restored.get(0).getId());
    }

    @Test public void failureAfterFirstActionRestoresIndexAndDetails() throws Exception {
        store.saveIndex(ws,new MemoryIndex());
        byte[] before = Files.readAllBytes(index);
        MemoryFileStore broken = new MemoryFileStore(base) {
            int writes;
            @Override public void writeDetail(String workspace,MemoryEntry entry) {
                super.writeDetail(workspace,entry);
                if (++writes == 2) throw new IllegalStateException("injected");
            }
        };
        try {
            broken.applyActions(ws,Arrays.asList(add("一个",false),add("两个",false)),broken.loadIndex(ws),10);
            fail();
        } catch (IllegalStateException expected) { assertEquals("injected",expected.getMessage()); }
        assertArrayEquals(before,Files.readAllBytes(index));
        try (java.util.stream.Stream<Path> stream = Files.list(index.resolveSibling("memories"))) {
            assertEquals(0,stream.count());
        }
    }

    @Test public void interruptedBatchRecoveredOnNextOpen() throws Exception {
        store.saveIndex(ws,new MemoryIndex());
        MemoryBatch batch = new MemoryBatch(index.getParent());
        batch.remember(index);
        Path created = index.resolveSibling("memories/extra.md");
        batch.remember(created);
        Files.write(created,new byte[]{1});
        Files.write(index,new byte[]{2});
        assertTrue(new MemoryFileStore(base).listMemories(ws).isEmpty());
        assertFalse(Files.exists(created));
    }

    @Test public void pinsSurviveCapacityAndDeletion() throws Exception {
        store.applyActions(ws, Arrays.asList(add("桌面授权",true),add("部署回滚",false),add("安卓通知",false)),
                new MemoryIndex(),2);
        MemoryIndex current = store.loadIndex(ws);
        assertEquals(2,current.getMemories().size());
        MemoryAction deletion = new MemoryAction();
        deletion.setAction(MemoryAction.ActionType.DELETE);
        deletion.setId(current.getMemories().get(0).getId());
        store.applyActions(ws,Collections.singletonList(deletion),current,2);
        assertTrue(store.listMemories(ws).get(0).isPinned());
        assertEquals(2,store.listMemories(ws).size());
    }

    @Test public void searchIsScopedAndReadOnly() throws Exception {
        MemoryConfig config = new MemoryConfig();
        config.setBaseDir(base);
        config.setWriteEnabled(false);
        MemoryManager manager = new MemoryManager(config,null);
        store.applyActions(ws,Collections.singletonList(add("中心部署",false)),new MemoryIndex(),10);
        JsonObject request = new JsonObject();
        request.addProperty("query","部署");
        assertEquals("[]",manager.memoryTool("other","memory_search",request));
        JsonObject row = JsonParser.parseString(manager.memoryTool(ws,"memory_search",request)).getAsJsonArray().get(0).getAsJsonObject();
        request.add("id",row.get("id"));
        assertTrue(manager.memoryTool(ws,"memory_read",request).contains("正文"));
        assertEquals(0,store.listMemories(ws).get(0).getAccessCount());
        config.setReadEnabled(false);
        try { manager.memoryTool(ws,"memory_read",request); fail(); } catch (IllegalStateException expected) {}
    }

    @Test public void updateRollbackIncludesArchiveAndRestoresBeforeImage() throws Exception {
        store.applyActions(ws,Collections.singletonList(add("回滚前",false)),new MemoryIndex(),1);
        MemoryEntry entry = store.listMemories(ws).get(0);
        byte[] original = Files.readAllBytes(Paths.get(entry.getFile()));
        try {
            store.transaction(ws, () -> {
                store.deleteMemory(ws,entry.getId());
                throw new IllegalStateException("rollback");
            });
            fail();
        } catch (IllegalStateException expected) { assertEquals("rollback",expected.getMessage()); }
        assertArrayEquals(original,Files.readAllBytes(Paths.get(entry.getFile())));
        assertEquals(entry.getId(),store.listMemories(ws).get(0).getId());
        try (java.util.stream.Stream<Path> archived = Files.list(index.resolveSibling("archive"))) {
            assertEquals(0,archived.count());
        }
    }

    @Test public void manualPinAndSessionReset() throws Exception {
        MemoryConfig config = new MemoryConfig();
        config.setBaseDir(base);
        MemoryManager manager = new MemoryManager(config,null);
        store.applyActions(ws,Collections.singletonList(add("授权规则",false)),new MemoryIndex(),10);
        String id = store.listMemories(ws).get(0).getId();
        manager.setPinned(ws,id,true);
        MemoryPromptState state = new MemoryPromptState();
        String q = state.query("a","无关主题",true);
        assertTrue(manager.buildMemoryPrompt(ws,q,state,true).contains("授权规则"));
        assertEquals("",manager.buildMemoryPrompt(ws,q,state,false));
        state.query("b","无关主题",false);
        assertTrue(manager.buildMemoryPrompt(ws,q,state,false).contains("授权规则"));
        manager.setPinned(ws,id,false);
        assertEquals("",manager.buildMemoryPrompt(ws,q,new MemoryPromptState(),false));
        assertEquals(0L,manager.health(ws).get("pinned"));
    }

    @Test public void retrievalAtScale() {
        for (int count : new int[]{500,2500}) {
            MemoryIndex data = new MemoryIndex();
            for (int i = 0; i < count; i++) {
                MemoryEntry e = new MemoryEntry();
                e.setId("m"+i);
                e.setTitle("部署配置项 "+i);
                e.setSummary("环境回滚和部署记录 "+i);
                data.getMemories().add(e);
            }
            data.getMemories().get(count-1).setTitle("部署 channelDeliveryContext");
            MemoryRetriever r = new MemoryRetriever(data);
            long[] samples = new long[100];
            for (int i=0;i<samples.length;i++) {
                long start = System.nanoTime();
                List<MemoryEntry> results = r.search("部署 channelDeliveryContext",10);
                samples[i] = System.nanoTime()-start;
                assertEquals("m"+(count-1),results.get(0).getId());
            }
            Arrays.sort(samples);
            System.out.println("Memory retrieval size=" + count + " warm p95 ms=" + samples[94]/1e6);
        }
    }

    @Test public void realSnapshotWhenProvided() throws Exception {
        String source = System.getenv("MEMORY_V1_FIXTURE");
        if (source == null) return;
        Path fixture = Paths.get(source);
        for (String directory : Arrays.asList("archive","memories")) {
            Path target = Files.createDirectories(index.resolveSibling(directory));
            try (DirectoryStream<Path> files = Files.newDirectoryStream(fixture.resolve(directory),"*.md")) {
                for (Path file : files) Files.copy(file,target.resolve(file.getFileName()));
            }
        }
        if (Files.exists(fixture.resolve("ARCHIVE_INDEX.json")))
            Files.copy(fixture.resolve("ARCHIVE_INDEX.json"), index.resolveSibling("ARCHIVE_INDEX.json"));
        String json = new String(Files.readAllBytes(fixture.resolve("MEMORY_INDEX.json")),StandardCharsets.UTF_8)
                .replace(source,index.getParent().toString());
        Files.write(index,json.getBytes(StandardCharsets.UTF_8));
        int original = JsonParser.parseString(json).getAsJsonObject().getAsJsonArray("memories").size();
        assertEquals(original,store.listMemories(ws).size());
        for (MemoryEntry entry : store.listMemories(ws)) {
            Path path = Paths.get(entry.getFile());
            assertEquals(index.resolveSibling("memories"),path.getParent());
            assertArrayEquals(Files.readAllBytes(fixture.resolve("memories").resolve(path.getFileName())),Files.readAllBytes(path));
        }
        JsonArray inventory = JsonParser.parseString(new String(Files.readAllBytes(index.resolveSibling("ARCHIVE_INDEX.json")),
                StandardCharsets.UTF_8)).getAsJsonArray();
        System.out.println("Memory snapshot migrated entries=" + original + " excluded=" + inventory.size());
    }
}
