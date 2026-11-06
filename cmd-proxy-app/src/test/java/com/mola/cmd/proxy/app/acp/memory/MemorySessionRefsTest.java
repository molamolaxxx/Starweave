package com.mola.cmd.proxy.app.acp.memory;

import com.mola.cmd.proxy.app.acp.AcpRobotParam;
import com.mola.cmd.proxy.app.acp.acpclient.AcpClientIdentity;
import com.mola.cmd.proxy.app.acp.acpclient.context.ConversationHistoryManager;
import com.mola.cmd.proxy.app.acp.sessionquery.ConversationQueryService;
import com.google.gson.*;
import com.mola.cmd.proxy.app.acp.acpclient.context.ContextMessage;
import com.mola.cmd.proxy.app.acp.memory.model.*;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.lang.reflect.Method;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class MemorySessionRefsTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private MemoryFileStore store;
    private String workspace;

    @Before public void setUp() throws Exception {
        workspace = temp.newFolder("workspace").getAbsolutePath();
        store = new MemoryFileStore(temp.newFolder("memory").getAbsolutePath());
    }

    private MemoryAction add(String title) {
        MemoryAction action = new MemoryAction();
        action.setAction(MemoryAction.ActionType.ADD);
        action.setType("project"); action.setTitle(title);
        action.setSummary("summary"); action.setDetail("detail");
        return action;
    }

    private void apply(MemoryAction action, String session) {
        store.applyActions(workspace, Collections.singletonList(action), store.loadIndex(workspace), 50, session);
    }

    private MemoryEntry entry() { return store.loadIndex(workspace).getMemories().get(0); }
    private String text(MemoryEntry entry) throws Exception {
        return new String(Files.readAllBytes(Paths.get(entry.getFile())), StandardCharsets.UTF_8);
    }

    @Test public void updateAfterReloadAndRenameAccumulatesDistinctSessions() throws Exception {
        String source = "session-A,with\"quote";
        apply(add("first"), source);
        Path oldPath = Paths.get(entry().getFile());
        MemoryAction update = new MemoryAction();
        update.setAction(MemoryAction.ActionType.UPDATE); update.setId(entry().getId());
        update.setTitle("renamed");
        apply(update, "session-B"); apply(update, source);
        assertEquals(Arrays.asList(source, "session-B"), store.readSessionRefs(entry()));
        assertFalse(Files.exists(oldPath));
        assertTrue(text(entry()).contains("session_ref: ["));
        String index = new String(Files.readAllBytes(Paths.get(store.getIndexPath(workspace))), StandardCharsets.UTF_8);
        assertFalse(index.contains("sessionRefs") || index.contains("session_ref"));
        store.reconcileSyncedDetails(workspace, Collections.singleton(Paths.get(entry().getFile()).getFileName().toString()));
        apply(update, "session-C");
        assertEquals(Arrays.asList(source, "session-B", "session-C"), store.readSessionRefs(entry()));
    }

    @Test public void noOperationDoesNotRecordSessionAndMissingSourceIsAllowed() throws Exception {
        apply(add("no-source"), null);
        assertTrue(store.readSessionRefs(entry()).isEmpty());
        MemoryAction noop = new MemoryAction(); noop.setAction(MemoryAction.ActionType.NOOP);
        apply(noop, "irrelevant-session");
        assertTrue(store.readSessionRefs(entry()).isEmpty());
    }

    @Test public void dreamMergeInheritsSourcesWithoutAddingDreamSession() throws Exception {
        apply(add("one"), "A"); apply(add("two"), "B");
        MemoryIndex index = store.loadIndex(workspace);
        DreamAction action = new DreamAction(); action.setAction(DreamAction.ActionType.MERGE);
        action.setSourceIds(Arrays.asList(index.getMemories().get(0).getId(), index.getMemories().get(1).getId()));
        DreamAction.MergeResult result = new DreamAction.MergeResult();
        result.setType("project"); result.setTitle("merged"); result.setSummary("summary"); result.setDetail("merged detail");
        action.setResult(result);
        MemoryDreamer dreamer = new MemoryDreamer(new MemoryConfig(), store, new AcpRobotParam());
        Method method = MemoryDreamer.class.getDeclaredMethod("applyDreamActions", String.class, List.class, MemoryIndex.class);
        method.setAccessible(true);
        int[] counts = (int[]) method.invoke(dreamer, workspace, Collections.singletonList(action), index);
        assertEquals(1, counts[0]);
        assertEquals(1, store.loadIndex(workspace).getMemories().size());
        assertEquals(Arrays.asList("A", "B"), store.readSessionRefs(entry()));
    }

    @Test public void extractionRecordsMcpSessionRefAndReadsSourceHistoryDirectly() throws Exception {
        ConversationHistoryManager history = new ConversationHistoryManager(
                AcpClientIdentity.main("group", "source-agent", "source-agent"), temp.newFolder("sessions").toPath());
        history.addUserMessage("remember"); history.flushTurn("main-session");
        ConversationQueryService query = new ConversationQueryService(history.getQueryRoot(), history.getQueryNamespace(),
                history.getQueryAgentName(), () -> "main-session", () -> history.queryCurrentHistory("main-session"));
        String sourceRef = query.sessionReference("main-session");
        MemoryExtractor extractor = new MemoryExtractor(new MemoryConfig(), store, new AcpRobotParam(), null,
                new MemoryScopeLockRegistry(), (path, group, timeout, robot, config) -> new MemoryExtractor.MemoryExtractionClient() {
                    public String sendPromptSync(String prompt) {
                        return "[{\"action\":\"ADD\",\"type\":\"project\",\"title\":\"extracted\",\"summary\":\"summary\",\"detail\":\"detail\",\"session_ref\":[\"fabricated\"]}]";
                    }
                    public void sleep() { }
                    public void close() { }
                });
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Throwable> error = new AtomicReference<>();
        try {
            extractor.submitExtractFull(sourceRef, workspace,
                    Collections.singletonList(new ContextMessage(ContextMessage.Role.USER, "remember")),
                    done::countDown, failure -> { error.set(failure); done.countDown(); });
            assertTrue(done.await(5, TimeUnit.SECONDS));
            assertNull(error.get());
            assertEquals(Collections.singletonList(sourceRef), store.readSessionRefs(entry()));
            assertFalse(text(entry()).contains("main-session"));
            JsonArray refs = new JsonArray(); refs.add(store.readSessionRefs(entry()).get(0));
            JsonObject args = new JsonObject(); args.add("session_refs", refs);
            JsonObject read = JsonParser.parseString(query.readHistory(args)).getAsJsonObject()
                    .getAsJsonArray("sessions").get(0).getAsJsonObject();
            assertFalse(read.has("error"));
            assertEquals("remember", read.getAsJsonArray("messages").get(0).getAsJsonObject().get("content").getAsString());
        } finally { extractor.shutdown(); query.close(); }
    }
}
