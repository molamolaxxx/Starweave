package com.mola.cmd.proxy.app.acp.acpclient;

import com.google.gson.JsonObject;
import com.mola.cmd.proxy.app.acp.AcpRobotParam;
import com.mola.cmd.proxy.app.acp.acpclient.agent.AgentProvider;
import com.mola.cmd.proxy.app.acp.acpclient.listener.AcpResponseListener;
import com.mola.cmd.proxy.app.acp.channel.ChannelTalkToMessage;
import com.mola.cmd.proxy.app.acp.channel.ChannelAdapter;
import com.mola.cmd.proxy.app.acp.channel.ChannelTalkToGateway;
import com.mola.cmd.proxy.app.acp.channel.model.ChannelBinding;
import com.mola.cmd.proxy.app.acp.channel.model.ChannelConfig;
import com.mola.cmd.proxy.app.acp.channel.model.ChannelDeliveryContext;
import com.mola.cmd.proxy.app.acp.channel.model.ChannelReplyRoute;
import com.mola.cmd.proxy.app.acp.channel.model.ChannelSendResult;
import com.mola.cmd.proxy.app.acp.channel.model.ChannelStatus;
import com.mola.cmd.proxy.app.acp.channel.model.ChannelTurnContext;
import com.mola.cmd.proxy.app.acp.channel.model.ChannelTurnProgress;
import com.mola.cmd.proxy.app.acp.talkto.TalkToDispatcher;
import com.mola.cmd.proxy.app.acp.talkto.model.ContactRef;
import com.mola.cmd.proxy.app.acp.talkto.model.RemoteMainMessage;
import com.mola.cmd.proxy.app.acp.talkto.model.TalkToMessage;
import com.mola.cmd.proxy.app.acp.talkto.model.TalkToRequest;
import com.mola.cmd.proxy.app.acp.talkto.model.TalkToTrace;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Arrays;
import java.util.ArrayList;

import static org.junit.Assert.*;

public class ChannelInboundDeliveryTest {

    @Test
    public void scheduledOutputAndItsTalkToContinuationStayInTheSession() throws Exception {
        assertChannelOutputStaysInTheSession(new FakeClient("scheduled-group"),
                PromptOptions.forScheduleExecution(null, message("schedule-route").getTurnContext()),
                PromptOptions.forScheduleExecution(null, message("schedule-delegated-route").getTurnContext()),
                "channel:wecom:restored-chat-1");
    }

    @Test
    public void ordinaryChannelOutputAndItsTalkToContinuationStayInTheSession() throws Exception {
        FakeClient client = new FakeClient("ordinary-group");
        assertChannelOutputStaysInTheSession(client,
                client.promptOptionsForInboundTalkTo(message("ordinary-route")),
                client.promptOptionsForInboundTalkTo(message("ordinary-delegated-route")),
                "channel:wecom:restored-chat-1");
    }

    @Test
    public void taskCompletionRepliesOnlyWhenExplicitAndUsesTheSavedConversation() throws Exception {
        try (FakeClient client = new FakeClient("bound-group")) {
            ChannelConfig config = new ChannelConfig();
            config.setId("wecom");
            config.setEnabled(true);
            config.setDefaultChatId("different-default");
            ChannelBinding binding = new ChannelBinding();
            binding.setGroupId("bound-group");
            config.setBinding(binding);
            List<String> sentTo = new ArrayList<>();
            ChannelAdapter adapter = new ChannelAdapter() {
                public String getChannelId() { return config.getId(); }
                public ChannelStatus getStatus() { return null; }
                public void start() { }
                public void stop() { }
                public ChannelSendResult send(ChannelReplyRoute route, String text) {
                    throw new AssertionError("Task completion must not replay the original request");
                }
                public ChannelSendResult sendProactive(String chatId, String text) {
                    sentTo.add(chatId);
                    return ChannelSendResult.success("proactive");
                }
            };
            Constructor<ChannelTalkToGateway> constructor =
                    ChannelTalkToGateway.class.getDeclaredConstructor(Map.class, Map.class);
            constructor.setAccessible(true);
            ChannelTalkToGateway gateway = constructor.newInstance(
                    Collections.singletonMap("wecom", adapter), Collections.singletonMap("wecom", config));
            TalkToDispatcher dispatcher = dispatcher();
            dispatcher.registerExternalGateway(gateway);
            client.setTalkToSupport(dispatcher, null, Collections.emptyMap());

            for (String type : Arrays.asList("single", "group")) {
                String address = "original-" + type;
                PromptOptions completion = PromptOptions.forTaskNotification();
                completion.setTaskPublisherChannel(new ChannelDeliveryContext(
                        "wecom", type, address, "original-user", "User", "bound-group"));
                assertTrue(client.restoreTaskPublisherChannel("completed", completion).contains("talk_to"));
                assertEquals("original-user", completion.getAuthPrincipalContext().getPrincipalId());
                TalkToRequest reply = client.resolveChannelReplyTarget(
                        new TalkToRequest("回复", "result", 0), completion);
                assertFalse(dispatcher.deliver(reply, "agent", null, client.getGroupId(), null).contains("发送失败"));
                assertEquals("巡检正常", completeTurn(client, completion));
            }
            assertEquals(Arrays.asList("original-single", "original-group"), sentTo);

            config.setInboundAllowlistEnabled(true);
            PromptOptions blocked = PromptOptions.forTaskNotification();
            blocked.setTaskPublisherChannel(new ChannelDeliveryContext(
                    "wecom", "group", "original-group", "original-user", "User", "bound-group"));
            assertEquals("completed", client.restoreTaskPublisherChannel("completed", blocked));
            assertFalse(blocked.hasChannelTurnContext());
            assertEquals("巡检正常", completeTurn(client, blocked));
            assertEquals(Arrays.asList("original-single", "original-group"), sentTo);
        }
    }

    @Test
    public void collaborationSurvivesCancellationWithOrWithoutAnInterveningUser() throws Exception {
        for (String nextUser : Arrays.asList(null, "original-user", "different-user")) {
            try (FakeClient client = new FakeClient("cancelled-group")) {
                CountingDispatcher dispatcher = new CountingDispatcher();
                client.setTalkToSupport(dispatcher, null, Collections.emptyMap());
                PromptOptions original = channelOptions("original-user", "original-chat");
                TalkToTrace request = register(client, original);

                completeTurn(client, original, "cancelled");
                assertEquals(Collections.singletonList("channel:wecom:original-chat:CANCELLED"), dispatcher.progress);
                assertEquals("channel:wecom:original-chat", dispatcher.lastReleasedTarget);

                if (nextUser != null) {
                    PromptOptions intervening = channelOptions(nextUser, "next-chat");
                    assertEquals("channel:wecom:next-chat", client.resolveChannelReplyTarget(
                            new TalkToRequest("回复", "new task", 0), intervening).getTarget());
                    completeTurn(client, intervening, "cancelled");
                }

                PromptOptions reply = client.promptOptionsForInboundTalkTo(localReply(request, "reviewer-group"));
                assertTrue(reply.isRestoredChannelContinuation());
                assertEquals("original-chat", reply.getChannelTurnContext().getConversationAddress());
                assertEquals("original-user", reply.getAuthPrincipalContext().getPrincipalId());
                assertEquals("channel:wecom:restored-original-chat", client.resolveChannelReplyTarget(
                        new TalkToRequest("回复", "old task", 0), reply).getTarget());
            }
        }
    }

    private static void assertChannelOutputStaysInTheSession(
            FakeClient client, PromptOptions direct, PromptOptions delegated, String replyTarget)
            throws Exception {
        CountingDispatcher dispatcher = new CountingDispatcher();
        client.setTalkToSupport(dispatcher, null, Collections.emptyMap());
        assertEquals("巡检正常", completeTurn(client, direct));
        assertEquals(0, dispatcher.sendCount);

        TalkToTrace request = register(client, delegated);
        client.releaseChannelTurn(delegated);
        TalkToDispatcher.sendInboundMessage(client, localReply(request, "reviewer-group"));
        PromptOptions continuation = client.lastOptions;
        assertTrue(continuation.isRestoredChannelContinuation());
        assertTrue(client.lastPrompt.contains("最终输出不会自动发送到该会话"));
        TalkToRequest explicitReply = client.resolveChannelReplyTarget(
                new TalkToRequest("回复", "异常告警", 0), continuation.forNewSession());
        assertEquals(replyTarget, explicitReply.getTarget());

        assertEquals("巡检正常", completeTurn(client, continuation));
        assertEquals(0, dispatcher.sendCount);
        assertEquals(3, dispatcher.releaseCount);
    }

    private static String completeTurn(FakeClient client, PromptOptions options) throws Exception {
        return completeTurn(client, options, "end_turn");
    }

    private static String completeTurn(FakeClient client, PromptOptions options, String stopReason)
            throws Exception {
        client.writer = new BufferedWriter(new StringWriter());
        client.reader = new BufferedReader(new StringReader(
                "{\"method\":\"session/update\",\"params\":{\"update\":{"
                + "\"sessionUpdate\":\"agent_message_chunk\","
                + "\"content\":{\"type\":\"text\",\"text\":\"巡检正常\"}}}}\n"
                + "{\"id\":\"" + client.idCounter.get()
                + "\",\"result\":{\"stopReason\":\"" + stopReason + "\"}}\n"));
        StringBuilder result = new StringBuilder();
        AcpResponseListener listener = new AcpResponseListener() {
            public void onMessage(String text) { }
            public void onToolCall(String id, String title, String status, JsonObject update) { }
            public void onComplete(String text) { result.append(text); }
            public void onError(Exception error) { throw new AssertionError(error); }
        };
        Method method = AcpClient.class.getDeclaredMethod("sendPrompt", String.class,
                Collection.class, Collection.class, List.class, AcpResponseListener.class,
                PromptOptions.class);
        method.setAccessible(true);
        method.invoke(client, "inspect", Collections.emptyList(), Collections.emptyList(),
                Collections.emptyList(), listener, options);
        return result.toString();
    }

    @Test
    public void readyClientReceivesImmediatelyWithoutChangingItsSession() {
        FakeClient client = new FakeClient("bound-group");
        client.setReady();
        TalkToDispatcher dispatcher = dispatcher();
        String sessionBefore = client.getSessionId();

        TalkToDispatcher.InboundDeliveryResult result = dispatcher.deliverInbound(
                "bound-group", client, message("r1"));

        assertEquals(TalkToDispatcher.InboundDeliveryResult.Status.DIRECT, result.getStatus());
        assertNotNull(client.lastPrompt);
        assertTrue(client.lastPrompt.contains("最终输出不会自动发送到该会话"));
        assertTrue(client.lastPrompt.contains("调用 talk_to 并将 target 设为“回复”"));
        assertFalse(client.lastPrompt.contains("选择对应 target"));
        assertFalse(client.lastPrompt.contains("\"action\""));
        assertFalse(client.lastPrompt.contains("同一逻辑 turn 可以回复多次"));
        assertFalse(client.lastPrompt.contains("reply_to_origin"));
        assertFalse(client.lastPrompt.contains("channel:wecom:r1"));
        assertNotNull(client.lastOptions.getChannelTurnContext());
        assertEquals("channel:wecom:r1",
                client.lastOptions.getChannelTurnContext().getReplyTarget());
        assertEquals(sessionBefore, client.getSessionId());
    }

    @Test
    public void internalTalkToCarriesServerTraceIntoReplyTurnOptions() {
        FakeClient client = new FakeClient("bound-group");
        client.setReady();
        TalkToTrace trace = new TalkToTrace(
                "cascade-1", "message-1", null, 3, 100L);
        TalkToMessage message = new TalkToMessage(
                "reviewer", "result", 0, Collections.emptyList(), null, trace);

        TalkToDispatcher.sendInboundMessage(client, message);

        assertNotNull(client.lastOptions);
        assertTrue(client.lastOptions.isInboundTalkTo());
        assertSame(trace, client.lastOptions.talkToParentFor("reviewer"));
    }

    @Test
    public void busyClientUsesExactGroupQueueAndRejectsSixthMessage() {
        FakeClient client = new FakeClient("bound-group");
        client.setBusy();
        TalkToDispatcher dispatcher = dispatcher();

        for (int i = 1; i <= 5; i++) {
            TalkToDispatcher.InboundDeliveryResult result = dispatcher.deliverInbound(
                    "bound-group", client, message("r" + i));
            assertEquals(TalkToDispatcher.InboundDeliveryResult.Status.QUEUED, result.getStatus());
            assertEquals(i, result.getQueuePosition());
        }
        TalkToDispatcher.InboundDeliveryResult sixth = dispatcher.deliverInbound(
                "bound-group", client, message("r6"));

        assertEquals(TalkToDispatcher.InboundDeliveryResult.Status.REJECTED, sixth.getStatus());
        TalkToMessage first = dispatcher.pollInbox("same-robot", "bound-group");
        assertNotNull(first);
        assertEquals("channel:wecom:r1", first.getSender());
        assertNull(dispatcher.pollInbox("another-group"));
    }

    @Test
    public void localAttachmentsSurviveDirectAndQueuedInboundDelivery() {
        TalkToDispatcher dispatcher = dispatcher();
        FakeClient ready = new FakeClient("ready-group");
        ready.setReady();
        ChannelTalkToMessage direct = new ChannelTalkToMessage(
                "channel:wecom:r-direct", "wecom", "sender", "user-1",
                "group", "chat-1", "text", "inspect", null,
                Arrays.asList("/workspace/current.png"));

        assertEquals(TalkToDispatcher.InboundDeliveryResult.Status.DIRECT,
                dispatcher.deliverInbound("ready-group", ready, direct).getStatus());
        assertEquals(Arrays.asList("/workspace/current.png"), ready.lastLocalFiles);

        FakeClient busy = new FakeClient("busy-group");
        busy.setBusy();
        ChannelTalkToMessage queued = new ChannelTalkToMessage(
                "channel:wecom:r-queued", "wecom", "sender", "user-1",
                "group", "chat-1", "text", "inspect quote", null,
                Arrays.asList("/workspace/quote.png"));
        assertEquals(TalkToDispatcher.InboundDeliveryResult.Status.QUEUED,
                dispatcher.deliverInbound("busy-group", busy, queued).getStatus());
        assertEquals(Arrays.asList("/workspace/quote.png"),
                dispatcher.pollInbox("busy-group").getLocalAttachments());
    }

    @Test
    public void onlyReplyAliasIsPinnedToCurrentChannelTurn() {
        FakeClient client = new FakeClient("bound-group");
        PromptOptions options = PromptOptions.forChannelReply(
                message("reply-token").getTurnContext());

        TalkToRequest reply = client.resolveChannelReplyTarget(
                new TalkToRequest("回复", "one", 0), options);
        TalkToRequest proactive = client.resolveChannelReplyTarget(
                new TalkToRequest("channel:another", "two", 0), options);
        TalkToRequest teammate = client.resolveChannelReplyTarget(
                new TalkToRequest("reviewer", "three", 0), options);

        assertEquals("channel:wecom:reply-token", reply.getTarget());
        assertEquals("channel:another", proactive.getTarget());
        assertEquals("reviewer", teammate.getTarget());
        assertEquals(1, options.getChannelReplyAttempts());
    }

    @Test
    public void realLocalDispatcherQueuesReplyAndRestoresItAfterCancellation() throws Exception {
        AcpClientRegistry registry = new AcpClientRegistry(new AcpClientRegistry.ClientFactory() {
            @Override
            public AcpClient create(String workspace, String group, AcpRobotParam robot) {
                FakeClient client = new FakeClient(group);
                client.getRobotParam().setName(robot.getName());
                return client;
            }

            @Override
            public AcpClient create(String workspace, AcpClientIdentity identity, AcpRobotParam robot) {
                throw new UnsupportedOperationException();
            }
        });
        Map<String, AcpRobotParam> robots = new java.util.HashMap<>();
        Map<String, String> routes = new java.util.HashMap<>();
        for (String agent : Arrays.asList("origin", "reviewer")) {
            AcpRobotParam robot = new AcpRobotParam();
            robot.setName(agent);
            robots.put(agent, robot);
            routes.put("MOLACHAT:owner:" + agent, agent);
        }
        CountingDispatcher dispatcher = new CountingDispatcher(robots, registry, routes);
        try {
            FakeClient origin = (FakeClient) registry.createSession("origin", ".", robots.get("origin"), null);
            FakeClient reviewer = (FakeClient) registry.createSession("reviewer", ".", robots.get("reviewer"), null);
            origin.setTalkToSupport(dispatcher, null, Collections.emptyMap());
            PromptOptions incoming = channelOptions("original-user", "original-chat");
            origin.setBusy();

            TalkToRequest request = new TalkToRequest("reviewer", "inspect", 0)
                    .withDeliveryTracker((trace, responder) -> origin.recordPendingChannelReply(
                            trace, responder, ChannelDeliveryContext.from(incoming.getChannelTurnContext())));
            assertTrue(dispatcher.deliver(request, "origin", "owner", "origin", null, null).contains("已成功"));
            TalkToRequest reply = new TalkToRequest("origin", "done", 0,
                    reviewer.lastOptions.talkToParentFor("origin"));
            assertTrue(dispatcher.deliver(reply, "reviewer", "owner", "reviewer", null, null).contains("队列"));

            completeTurn(origin, incoming, "cancelled");
            TalkToMessage queuedReply = dispatcher.pollInbox("origin");
            assertNotNull(queuedReply);
            assertFalse(queuedReply.isBatchable());
            TalkToDispatcher.sendInboundMessage(origin, queuedReply);
            assertTrue(origin.lastOptions.isRestoredChannelContinuation());
            assertEquals("original-chat", origin.lastOptions.getChannelTurnContext().getConversationAddress());
        } finally {
            registry.closeAll();
        }
    }

    @Test
    public void exactReplyRestoresOnlyOnceAndUnrelatedMessageCannotConsumeIt() {
        FakeClient client = new FakeClient("bound-group");
        client.setTalkToSupport(new CountingDispatcher(), null, Collections.emptyMap());
        TalkToTrace request = register(client, channelOptions("sender", "chat"));

        TalkToDispatcher.sendInboundMessage(client, new TalkToMessage("reviewer", "unrelated", 1));
        assertFalse(client.lastOptions.hasChannelTurnContext());
        assertTrue(client.lastPrompt.contains("不可用"));
        assertFalse(client.promptOptionsForInboundTalkTo(localReply(request, "other-group")).hasChannelTurnContext());

        TalkToMessage reply = localReply(request, "reviewer-group");
        TalkToDispatcher.sendInboundMessage(client, reply);
        assertTrue(client.lastOptions.isRestoredChannelContinuation());
        assertTrue(client.lastPrompt.contains("[信道续接]"));
        assertFalse(client.promptOptionsForInboundTalkTo(reply).hasChannelTurnContext());

        TalkToTrace rejected = TalkToTrace.root();
        client.recordPendingChannelReply(rejected, "local:reviewer-group", ChannelDeliveryContext.from(
                channelOptions("sender", "chat").getChannelTurnContext())).run();
        assertFalse(client.promptOptionsForInboundTalkTo(localReply(rejected, "reviewer-group")).hasChannelTurnContext());
    }

    @Test
    public void remoteReplyMustHaveValidatedReturnRoute() {
        FakeClient client = new FakeClient("bound-group");
        client.setTalkToSupport(new CountingDispatcher(), null, Collections.emptyMap());
        TalkToTrace request = TalkToTrace.root();
        client.recordPendingChannelReply(request, "remote:Remote / reviewer", ChannelDeliveryContext.from(
                channelOptions("sender", "chat").getChannelTurnContext()));
        RemoteMainMessage unsolicited = new RemoteMainMessage("Remote", "reviewer", "target", "grant",
                "reply", null, request.next());
        assertFalse(client.promptOptionsForInboundTalkTo(unsolicited).hasChannelTurnContext());
        RemoteMainMessage validated = new RemoteMainMessage("Remote", "reviewer", "target", null,
                "reply", null, request.next());
        assertEquals("chat", client.promptOptionsForInboundTalkTo(validated)
                .getChannelTurnContext().getConversationAddress());
    }

    @Test
    public void sameResponderCanReplyToTwoDistinctOriginsOutOfOrder() {
        FakeClient client = new FakeClient("bound-group");
        client.setTalkToSupport(new CountingDispatcher(), null, Collections.emptyMap());
        TalkToTrace first = register(client, channelOptions("first-user", "first-chat"));
        TalkToTrace second = register(client, channelOptions("second-user", "second-chat"));

        PromptOptions secondReply = client.promptOptionsForInboundTalkTo(localReply(second, "reviewer-group"));
        PromptOptions firstReply = client.promptOptionsForInboundTalkTo(localReply(first, "reviewer-group"));
        assertEquals("second-chat", secondReply.getChannelTurnContext().getConversationAddress());
        assertEquals("first-chat", firstReply.getChannelTurnContext().getConversationAddress());
    }

    @Test
    public void unavailableChannelBindingDoesNotRestoreChannel() {
        FakeClient client = new FakeClient("bound-group");
        client.setTalkToSupport(dispatcher(), null, Collections.emptyMap());
        TalkToTrace request = register(client, channelOptions("sender", "chat"));
        assertFalse(client.promptOptionsForInboundTalkTo(localReply(request, "reviewer-group")).hasChannelTurnContext());
    }

    private static TalkToTrace register(FakeClient client, PromptOptions origin) {
        TalkToTrace trace = TalkToTrace.root();
        client.recordPendingChannelReply(trace, "local:reviewer-group",
                ChannelDeliveryContext.from(origin.getChannelTurnContext()));
        return trace;
    }

    private static TalkToMessage localReply(TalkToTrace request, String group) {
        return new TalkToMessage("reviewer", "inspection complete", 1, Collections.emptyList(),
                null, request.next(), group, true);
    }

    private static PromptOptions channelOptions(String sender, String chat) {
        return PromptOptions.forChannelReply(ChannelTurnContext.owned("wecom", "channel:wecom:" + chat,
                "group", chat, sender, sender, "bound-group"));
    }

    private static ChannelTalkToMessage message(String route) {
        return new ChannelTalkToMessage("channel:wecom:" + route,
                "企业微信", "sender", "user-1", "group", "chat-1", "hello");
    }

    private static TalkToDispatcher dispatcher() {
        return new TalkToDispatcher(Collections.emptyMap(), AcpClientRegistry.getInstance(),
                Collections.emptyMap());
    }

    private static final class FakeClient extends AcpClient {
        private String lastPrompt;
        private List<String> lastLocalFiles = Collections.emptyList();
        private PromptOptions lastOptions;

        private FakeClient(String groupId) {
            super(new FakeProvider(), System.getProperty("java.io.tmpdir"), groupId, robot());
            setSessionId("existing-session");
        }

        private static AcpRobotParam robot() {
            AcpRobotParam robot = new AcpRobotParam();
            robot.setName("same-robot");
            return robot;
        }

        @Override public void start() { setReady(); }

        private void setReady() { state.set(State.READY); }
        private void setBusy() { state.set(State.BUSY); }

        @Override
        public void send(String userInput, List<Map<String, String>> files) {
            this.lastPrompt = userInput;
            state.set(State.BUSY);
        }

        @Override
        public void send(String userInput, List<Map<String, String>> files,
                         PromptOptions options) {
            this.lastPrompt = userInput;
            this.lastOptions = options;
            state.set(State.BUSY);
        }

        @Override
        public void sendLocalFiles(String userInput, List<String> localFiles) {
            this.lastPrompt = userInput;
            this.lastLocalFiles = localFiles;
            state.set(State.BUSY);
        }

        @Override
        public void sendLocalFiles(String userInput, List<String> localFiles,
                                   PromptOptions options) {
            this.lastPrompt = userInput;
            this.lastLocalFiles = localFiles;
            this.lastOptions = options;
            state.set(State.BUSY);
        }
    }

    private static final class FakeProvider implements AgentProvider {
        @Override public String getCommand() { return "unused"; }
        @Override public String[] getArgs() { return new String[0]; }
        @Override public List<Path> getMcpConfigPaths(String workspacePath) {
            return Collections.emptyList();
        }
        @Override public String getName() { return "fake"; }
        @Override public double extractContextUsage(JsonObject msg) { return -1; }
    }

    private static final class CountingDispatcher extends TalkToDispatcher {
        private int sendCount;
        private int releaseCount;
        private String lastReleasedTarget;
        private final List<String> progress = new java.util.ArrayList<>();

        private CountingDispatcher() {
            this(Collections.emptyMap(), AcpClientRegistry.getInstance(), Collections.emptyMap());
        }

        private CountingDispatcher(Map<String, AcpRobotParam> robots, AcpClientRegistry registry,
                                   Map<String, String> routes) {
            super(robots, registry, routes);
        }

        @Override
        public String deliver(TalkToRequest request, String senderName, String senderChatterId,
                              String senderGroupId, List<ContactRef> contacts) {
            sendCount++;
            return "已发送";
        }

        @Override
        public ChannelTurnContext restoreChannelTurn(ChannelDeliveryContext context, String owner) {
            return ChannelTurnContext.owned(context.getChannelId(),
                    "channel:wecom:restored-" + context.getConversationAddress(), context.getChatType(),
                    context.getConversationAddress(), context.getSenderId(), context.getSenderDisplayName(), owner);
        }

        @Override
        public void releaseExternalTarget(String target) {
            releaseCount++;
            lastReleasedTarget = target;
        }

        @Override
        public void updateChannelProgress(ChannelTurnContext context, ChannelTurnProgress state) {
            progress.add(context.getReplyTarget() + ":" + state.name());
        }
    }
}
