package com.mola.cmd.proxy.app.acp.acpclient;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mola.cmd.proxy.app.acp.AcpRobotParam;
import com.mola.cmd.proxy.app.acp.ContextContinuationConfig;
import com.mola.cmd.proxy.app.acp.acpclient.context.ContextMessage;
import com.mola.cmd.proxy.app.acp.acpclient.context.ConversationHistoryManager;
import com.mola.cmd.proxy.app.acp.action.ActionRuntimeRegistry;
import com.mola.cmd.proxy.app.acp.action.CmdProxyControlServer;
import com.mola.cmd.proxy.app.acp.action.CmdProxyMcpHttpHandler;
import com.mola.cmd.proxy.app.acp.acpclient.agent.AgentProvider;
import com.mola.cmd.proxy.app.acp.acpclient.listener.AcpResponseListener;
import com.mola.cmd.proxy.app.acp.channel.ChannelBoundTarget;
import com.mola.cmd.proxy.app.acp.channel.ChannelTalkToBridge;
import com.mola.cmd.proxy.app.acp.channel.ChannelTalkToGateway;
import com.mola.cmd.proxy.app.acp.channel.model.ChannelBinding;
import com.mola.cmd.proxy.app.acp.channel.model.ChannelConfig;
import com.mola.cmd.proxy.app.acp.channel.model.ChannelEvent;
import com.mola.cmd.proxy.app.acp.channel.model.ChannelReplyRoute;
import com.mola.cmd.proxy.app.acp.talkto.TalkToDispatcher;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/** Exercises the real send loop, runtime restart and second prompt using a tiny ACP process. */
public class AcpClientNewSessionProtocolTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @Test public void toolReturnsOnOldSessionThenFreshSessionReceivesPrompt() throws Exception {
        exercise(false);
    }

    @Test public void failedProviderTurnDoesNotRunAcceptedContinuation() throws Exception {
        exercise(true);
    }

    @Test public void contextThresholdRunsHandoffAndStartsFreshSession() throws Exception {
        exerciseContextContinuation("success", false, true);
    }

    @Test public void eachTeamMemberCanContinueItsOwnContext() throws Exception {
        exerciseContextContinuation("success", true, true);
    }

    @Test public void interruptModeQueuesChannelMessagesUntilHandoffFinishes() throws Exception {
        exerciseContextContinuation("queued-inbound", false, true);
    }

    @Test public void contextBelowThresholdDoesNotTrigger() throws Exception {
        exerciseContextContinuation("below", false, true);
    }

    @Test public void missingUsageDoesNotTrigger() throws Exception {
        exerciseContextContinuation("no-usage", false, true);
    }

    @Test public void disabledContinuationDoesNotTrigger() throws Exception {
        exerciseContextContinuation("disabled", false, false);
    }

    @Test public void failedNewSessionPreservesOldSessionAndSkipsRepeatedHandoff() throws Exception {
        exerciseContextContinuation("new-failure", false, true);
    }

    @Test public void handoffWithoutToolCallLeavesTheOldSessionUsable() throws Exception {
        exerciseContextContinuation("no-tool", false, true);
    }

    @Test public void failedHandoffPromptLeavesTheOldSessionUsable() throws Exception {
        exerciseContextContinuation("handoff-error", false, true);
    }

    @Test public void cancelledHandoffDoesNotUseQueuedNewSession() throws Exception {
        exerciseContextContinuation("cancelled", false, true);
    }

    private void exerciseContextContinuation(String mode, boolean team, boolean enabled) throws Exception {
        Path workspace = temporary.newFolder().toPath();
        AcpRobotParam robot = new AcpRobotParam();
        ContextContinuationConfig config = new ContextContinuationConfig();
        config.setEnabled(enabled);
        robot.setContextContinuation(config);
        robot.setName("agent");
        boolean queueInbound = mode.equals("queued-inbound");
        boolean rotated = mode.equals("success") || queueInbound;
        AtomicReference<ChannelTalkToBridge> channel = new AtomicReference<>();
        AtomicReference<String> previousSession = new AtomicReference<>();
        String group = "context-" + java.util.UUID.randomUUID();
        AcpClientIdentity identity = team ? AcpClientIdentity.team(group, group, "team/test/" + group, "owner",
                "team", "member", "agent") : AcpClientIdentity.main(group, group, "agent");
        AgentProvider provider = new ProtocolProvider(mode);
        List<String> trace = new CopyOnWriteArrayList<>();
        CountDownLatch firstReady = new CountDownLatch(queueInbound ? 3 : 1);
        AtomicReference<CountDownLatch> ready = new AtomicReference<>(firstReady);
        AtomicReference<Throwable> error = new AtomicReference<>();
        ConversationHistoryManager history = new ConversationHistoryManager(identity, workspace.resolve("history"));
        AcpClient client = new AcpClient(provider, workspace.toString(), identity, robot, history) {
            @Override protected void sendJsonInBackground(JsonObject request, AtomicReference<IOException> writeError) {
                String prompt = promptText(request);
                if (prompt.contains("【系统内部交接】")) {
                    trace.add("handoff");
                    if (queueInbound) {
                        assertTrue(isContextHandoffInProgress());
                        try {
                            assertFalse(requestTalkToInterrupt());
                        } catch (IOException failure) {
                            throw new AssertionError(failure);
                        }
                        assertChannelQueued(channel.get(), "handoff-inbound-summary");
                    }
                } else if (prompt.contains("【上下文延续】")) {
                    assertTrue(prompt.contains("等待用户确认下一步"));
                    trace.add("resume");
                    assertFalse(isContextHandoffInProgress());
                } else if (prompt.contains("handoff-inbound-")) {
                    assertNotEquals(previousSession.get(), request.getAsJsonObject("params").get("sessionId").getAsString());
                    trace.add(prompt.contains("handoff-inbound-summary") ? "inbound-summary" : "inbound-switch");
                }
                super.sendJsonInBackground(request, writeError);
            }
        };
        if (queueInbound) channel.set(interruptingChannel(client, group));
        client.setAfterTurnReady(() -> ready.get().countDown());
        client.setSessionTransitionListener((oldId, currentId, prompt, messageId, continuation) -> {
            if (!continuation || oldId.equals(currentId)) error.set(new AssertionError("wrong transition"));
            trace.add("rotated");
            if (queueInbound) {
                assertEquals(AbstractAcpClient.State.STARTING, client.getState());
                assertTrue(client.isContextHandoffInProgress());
                assertChannelQueued(channel.get(), "handoff-inbound-switch");
            }
        });
        client.setGlobalListener(new AcpResponseListener() {
            @Override public void onMessage(String text) { }
            @Override public void onToolCall(String id, String title, String status, JsonObject update) { }
            @Override public void onComplete(String response) { trace.add(response); }
            @Override public void onError(Exception failure) { error.set(failure); ready.get().countDown(); }
        });
        try (CmdProxyControlServer control = new CmdProxyControlServer()) {
            control.start();
            client.start();
            String original = client.getSessionId();
            previousSession.set(original);
            client.send("normal user message", null);
            assertTrue("first turn did not settle " + mode, firstReady.await(20, TimeUnit.SECONDS));
            assertNull(error.get());
            assertEquals(AbstractAcpClient.State.READY, client.getState());
            if (rotated) {
                assertNotEquals(original, client.getSessionId());
                assertEquals(queueInbound
                        ? java.util.Arrays.asList("original reply", "handoff", "rotated", "resume", "resumed reply",
                                "inbound-summary", "original reply", "inbound-switch", "original reply")
                        : java.util.Arrays.asList("original reply", "handoff", "rotated", "resume", "resumed reply"),
                        trace);
                if (!queueInbound) {
                    assertTrue(history.getUiHistory(client.getSessionId()).stream().noneMatch(message ->
                            message.getRole() == ContextMessage.Role.USER));
                }
            } else {
                assertEquals(original, client.getSessionId());
                boolean attempted = enabled && !mode.equals("below") && !mode.equals("no-usage");
                assertEquals(attempted ? java.util.Arrays.asList("original reply", "handoff")
                        : Collections.singletonList("original reply"), trace);
                assertTrue(history.getUiHistory(original).stream().noneMatch(message ->
                        message.getUserOrigin() == ContextMessage.UserOrigin.CONTEXT_HANDOFF));
                ready.set(new CountDownLatch(1));
                client.send("next user message", null);
                assertTrue("old session no longer usable", ready.get().await(20, TimeUnit.SECONDS));
                assertNull(error.get());
                assertEquals(original, client.getSessionId());
                assertEquals(attempted ? 1 : 0, Collections.frequency(trace, "handoff"));
            }
        } finally { client.close(); }
    }

    private static ChannelTalkToBridge interruptingChannel(AcpClient client, String group) {
        TalkToDispatcher dispatcher = new TalkToDispatcher(Collections.emptyMap(),
                AcpClientRegistry.getInstance(), Collections.emptyMap());
        dispatcher.setInterruptWhenBusy(true);
        client.setTalkToSupport(dispatcher, null, Collections.emptyMap());
        ChannelConfig config = new ChannelConfig();
        config.setId("wecom-handoff");
        config.setType(ChannelConfig.TYPE_WECOM_WS);
        config.setEnabled(true);
        config.setUserBehavior(ChannelConfig.USER_BEHAVIOR_INTERRUPT);
        ChannelBinding binding = new ChannelBinding();
        binding.setType(ChannelBinding.TYPE_MAIN);
        binding.setGroupId(group);
        config.setBinding(binding);
        java.util.Map<String, ChannelConfig> configs = Collections.singletonMap(config.getId(), config);
        return new ChannelTalkToBridge(configs, ignored -> new ChannelBoundTarget(client, dispatcher, group, group),
                new ChannelTalkToGateway(Collections.emptyMap()));
    }

    private static void assertChannelQueued(ChannelTalkToBridge bridge, String id) {
        ChannelEvent event = new ChannelEvent("wecom-handoff", id, "user", "sender", id,
                new ChannelReplyRoute(id, id, "user", "chat", "group", System.currentTimeMillis() + 60_000));
        TalkToDispatcher.InboundDeliveryResult result = bridge.onEvent(event);
        assertEquals(TalkToDispatcher.InboundDeliveryResult.Status.QUEUED, result.getStatus());
    }

    private static String promptText(JsonObject request) {
        return request.getAsJsonObject("params").getAsJsonArray("prompt")
                .get(0).getAsJsonObject().get("text").getAsString();
    }

    private void exercise(boolean fail) throws Exception {
        AcpClient client = new AcpClient(new ProtocolProvider(), temporary.newFolder().getAbsolutePath(),
                "protocol-" + java.util.UUID.randomUUID(), new AcpRobotParam());
        List<String> events = new CopyOnWriteArrayList<>();
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Throwable> error = new AtomicReference<>();
        AtomicReference<String> oldSession = new AtomicReference<>();
        client.setNewSessionListener((old, current, prompt, id) -> {
            assertEquals(oldSession.get(), old);
            assertNotEquals(old, current);
            assertEquals("next-prompt", prompt);
            events.add("rotated");
        });
        client.setGlobalListener(new AcpResponseListener() {
            @Override public void onMessage(String text) { }
            @Override public void onToolCall(String id, String title, String status, JsonObject update) {
                try {
                    JsonObject args = new JsonObject(); args.addProperty("prompt", "next-prompt");
                    String result = ActionRuntimeRegistry.getInstance().execute(
                            client.getAuthSessionId(), "new_session", args);
                    assertTrue(result.contains("已接收"));
                    assertEquals(oldSession.get(), client.getSessionId());
                    events.add("accepted");
                } catch (Throwable failure) { error.set(failure); done.countDown(); }
            }
            @Override public void onComplete(String response) {
                events.add(response);
                if ("next-prompt".equals(response)) done.countDown();
            }
            @Override public void onError(Exception failure) {
                error.set(failure); done.countDown();
            }
        });
        try {
            client.start();
            oldSession.set(client.getSessionId());
            client.send(fail ? "first-fail" : "first", null);
            assertTrue("execution did not complete", done.await(20, TimeUnit.SECONDS));
            if (fail) {
                assertNotNull(error.get());
                assertEquals(Collections.singletonList("accepted"), events);
                assertEquals(oldSession.get(), client.getSessionId());
            } else {
                assertNull(error.get());
                assertEquals(java.util.Arrays.asList("accepted", "first", "rotated", "next-prompt"), events);
                assertEquals(1, client.getHistoryManager().getTurnCount());
            }
        } finally { client.close(); }
    }

    private static final class ProtocolProvider implements AgentProvider {
        private final String contextMode;

        ProtocolProvider() { this(""); }
        ProtocolProvider(String contextMode) { this.contextMode = contextMode; }

        @Override public String getName() { return "protocol-test"; }
        @Override public String getCommand() { return Paths.get(System.getProperty("java.home"), "bin", "java").toString(); }
        @Override public String[] getArgs() {
            return new String[]{"-cp", System.getProperty("java.class.path"), FakeAgent.class.getName(), contextMode};
        }
        @Override public boolean supportsClientMcpServers() { return !contextMode.isEmpty(); }
        @Override public String getSessionCloseMethod() { return contextMode.isEmpty() ? "session/end" : "session/close"; }
        @Override public boolean closeInputAfterSessionClose() { return !contextMode.isEmpty(); }
        @Override public List<Path> getMcpConfigPaths(String workspace) { return Collections.emptyList(); }
    }

    public static final class FakeAgent {
        public static void main(String[] args) throws Exception {
            BufferedReader input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            String contextMode = args[0];
            int sessions = 0;
            JsonObject mcpServer = null;
            String line;
            while ((line = input.readLine()) != null) {
                JsonObject request = JsonParser.parseString(line).getAsJsonObject();
                String method = request.get("method").getAsString();
                if ("session/end".equals(method)) return;
                if (!request.has("id")) continue;
                JsonObject result = new JsonObject();
                if ("session/new".equals(method)) {
                    if (++sessions > 1 && "new-failure".equals(contextMode)) {
                        emitError(request);
                        continue;
                    }
                    if (!contextMode.isEmpty()) {
                        mcpServer = request.getAsJsonObject("params").getAsJsonArray("mcpServers")
                                .get(0).getAsJsonObject();
                    }
                    result.addProperty("sessionId", java.util.UUID.randomUUID().toString());
                }
                if ("session/prompt".equals(method)) {
                    String prompt = promptText(request);
                    if (!contextMode.isEmpty()) {
                        boolean handoff = prompt.contains("【系统内部交接】");
                        boolean resume = prompt.contains("【上下文延续】");
                        if (handoff && "handoff-error".equals(contextMode)) {
                            emitError(request);
                            continue;
                        }
                        if (handoff && !"no-tool".equals(contextMode)) callNewSessionTool(mcpServer);
                        JsonObject content = new JsonObject();
                        content.addProperty("type", "text");
                        content.addProperty("text", handoff ? "private summary output" : resume ? "resumed reply" : "original reply");
                        JsonObject update = new JsonObject();
                        update.addProperty("sessionUpdate", "agent_message_chunk");
                        update.add("content", content);
                        emitUpdate(request, update);
                        if (!"no-usage".equals(contextMode)) {
                            JsonObject usage = new JsonObject();
                            usage.addProperty("sessionUpdate", "usage_update");
                            usage.addProperty("used", "below".equals(contextMode)
                                    || prompt.contains("handoff-inbound-") ? 39 : 40);
                            usage.addProperty("size", 100);
                            emitUpdate(request, usage);
                        }
                        result.addProperty("stopReason", handoff && "cancelled".equals(contextMode) ? "cancelled" : "end_turn");
                        JsonObject response = response(request);
                        response.add("result", result);
                        System.out.println(response);
                        System.out.flush();
                        continue;
                    }
                    boolean first = prompt.contains("first");
                    if (first) {
                        JsonObject update = new JsonObject();
                        update.addProperty("sessionUpdate", "tool_call");
                        update.addProperty("toolCallId", "test-tool");
                        update.addProperty("title", "request-continuation");
                        update.addProperty("status", "pending");
                        emitUpdate(request, update);
                    }
                    if (prompt.contains("first-fail")) {
                        JsonObject failure = new JsonObject(); failure.addProperty("code", -32000);
                        failure.addProperty("message", "planned error");
                        JsonObject response = response(request); response.add("error", failure);
                        System.out.println(response); System.out.flush(); continue;
                    }
                    JsonObject content = new JsonObject(); content.addProperty("type", "text");
                    content.addProperty("text", first ? "first" : "next-prompt");
                    JsonObject update = new JsonObject(); update.addProperty("sessionUpdate", "agent_message_chunk");
                    update.add("content", content); emitUpdate(request, update);
                    result.addProperty("stopReason", "end_turn");
                }
                JsonObject response = response(request); response.add("result", result);
                System.out.println(response); System.out.flush();
            }
        }
        private static void callNewSessionTool(JsonObject server) throws Exception {
            HttpURLConnection connection = (HttpURLConnection) new URL(server.get("url").getAsString()).openConnection();
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(3000);
            connection.setReadTimeout(3000);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty(CmdProxyMcpHttpHandler.AUTH_SESSION_HEADER,
                    server.getAsJsonArray("headers").get(0).getAsJsonObject().get("value").getAsString());
            String body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\","
                    + "\"params\":{\"name\":\"new_session\",\"arguments\":{\"prompt\":\"等待用户确认下一步\"}}}";
            try (OutputStream output = connection.getOutputStream()) {
                output.write(body.getBytes(StandardCharsets.UTF_8));
            }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    connection.getInputStream(), StandardCharsets.UTF_8))) {
                JsonObject response = JsonParser.parseReader(reader).getAsJsonObject();
                if (!response.has("result") || response.getAsJsonObject("result").get("isError").getAsBoolean()) {
                    throw new IOException("new_session tool rejected: " + response);
                }
            } finally {
                connection.disconnect();
            }
        }

        private static void emitError(JsonObject request) {
            JsonObject failure = new JsonObject();
            failure.addProperty("code", -32000);
            failure.addProperty("message", "planned error");
            JsonObject response = response(request);
            response.add("error", failure);
            System.out.println(response);
            System.out.flush();
        }
        private static JsonObject response(JsonObject request) {
            JsonObject response = new JsonObject(); response.addProperty("jsonrpc", "2.0");
            response.add("id", request.get("id")); return response;
        }
        private static void emitUpdate(JsonObject request, JsonObject update) {
            JsonObject params = new JsonObject(); params.add("sessionId", request.getAsJsonObject("params").get("sessionId"));
            params.add("update", update); JsonObject notification = new JsonObject();
            notification.addProperty("jsonrpc", "2.0"); notification.addProperty("method", "session/update");
            notification.add("params", params); System.out.println(notification); System.out.flush();
        }
    }
}
