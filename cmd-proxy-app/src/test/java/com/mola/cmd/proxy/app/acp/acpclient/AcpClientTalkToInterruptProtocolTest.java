package com.mola.cmd.proxy.app.acp.acpclient;

import com.google.gson.*;
import com.mola.cmd.proxy.app.acp.AcpRobotParam;
import com.mola.cmd.proxy.app.acp.acpclient.agent.AgentProvider;
import com.mola.cmd.proxy.app.acp.acpclient.listener.AcpResponseListener;
import com.mola.cmd.proxy.app.acp.talkto.*;
import com.mola.cmd.proxy.app.acp.talkto.model.TalkToMessage;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.Assert.*;

/** Real ACP cancellation response must precede the next prompt, on the same session. */
public class AcpClientTalkToInterruptProtocolTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void cancellationDrainsInboxAndNextTurnCanBeInterruptedAgain() throws Exception {
        AcpRobotParam robot = new AcpRobotParam();
        robot.setName("protocol-target");
        AcpClient client = new AcpClient(new ProtocolProvider(), temporary.newFolder().getAbsolutePath(),
                "talkto-protocol", robot);
        TalkToDispatcher dispatcher = new TalkToDispatcher(Collections.emptyMap(),
                AcpClientRegistry.getInstance(), Collections.emptyMap());
        dispatcher.setInterruptWhenBusy(true);
        client.setTalkToSupport(dispatcher, new TalkToContextInjector(), Collections.emptyMap());
        BlockingQueue<String> started = new LinkedBlockingQueue<>();
        BlockingQueue<Exception> errors = new LinkedBlockingQueue<>();
        client.setGlobalListener(new AcpResponseListener() {
            public void onMessage(String text) { started.offer(text); }
            public void onToolCall(String id, String title, String status, JsonObject update) { }
            public void onComplete(String text) { }
            public void onError(Exception error) { errors.offer(error); }
        });
        try {
            client.start();
            String session = client.getSessionId();
            client.send("initial", null);
            assertEquals("started-1", started.poll(10, TimeUnit.SECONDS));
            assertTrue(dispatcher.deliverInbound("talkto-protocol", client,
                    new TalkToMessage("sender", "next", 0)).isInterruptRequested());
            assertEquals("started-2", started.poll(10, TimeUnit.SECONDS));
            assertTrue(dispatcher.deliverInbound("talkto-protocol", client,
                    new TalkToMessage("sender", "third", 0)).isInterruptRequested());
            assertEquals("started-3", started.poll(10, TimeUnit.SECONDS));
            assertEquals(session, client.getSessionId());
            assertTrue(errors.toString(), errors.isEmpty());
        } finally { client.close(); }
    }

    private static class ProtocolProvider implements AgentProvider {
        public String getName() { return "talkto-protocol-test"; }
        public String getCommand() { return Paths.get(System.getProperty("java.home"), "bin", "java").toString(); }
        public String[] getArgs() { return new String[]{"-cp", System.getProperty("java.class.path"), FakeAgent.class.getName()}; }
        public boolean supportsClientMcpServers() { return false; }
        public List<Path> getMcpConfigPaths(String workspace) { return Collections.emptyList(); }
    }

    public static class FakeAgent {
        public static void main(String[] args) throws Exception {
            BufferedReader input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            JsonObject active = null;
            int prompts = 0;
            String line;
            while ((line = input.readLine()) != null) {
                JsonObject request = JsonParser.parseString(line).getAsJsonObject();
                String method = request.get("method").getAsString();
                if ("session/end".equals(method)) return;
                if ("session/cancel".equals(method)) {
                    if (active != null) {
                        JsonObject result = new JsonObject(); result.addProperty("stopReason", "cancelled");
                        reply(active, result); active = null;
                    }
                    continue;
                }
                if (!request.has("id")) continue;
                JsonObject result = new JsonObject();
                if ("session/new".equals(method)) result.addProperty("sessionId", "same-session");
                if ("session/prompt".equals(method)) {
                    if (active != null) throw new AssertionError("overlapping prompts");
                    active = request;
                    JsonObject content = new JsonObject(); content.addProperty("type", "text");
                    content.addProperty("text", "started-" + (++prompts));
                    JsonObject update = new JsonObject(); update.addProperty("sessionUpdate", "agent_message_chunk");
                    update.add("content", content);
                    JsonObject params = new JsonObject(); params.addProperty("sessionId", "same-session"); params.add("update", update);
                    JsonObject notification = new JsonObject(); notification.addProperty("jsonrpc", "2.0");
                    notification.addProperty("method", "session/update"); notification.add("params", params);
                    System.out.println(notification); System.out.flush(); continue;
                }
                reply(request, result);
            }
        }
        private static void reply(JsonObject request, JsonObject result) {
            JsonObject response = new JsonObject(); response.addProperty("jsonrpc", "2.0");
            response.add("id", request.get("id")); response.add("result", result);
            System.out.println(response); System.out.flush();
        }
    }
}
