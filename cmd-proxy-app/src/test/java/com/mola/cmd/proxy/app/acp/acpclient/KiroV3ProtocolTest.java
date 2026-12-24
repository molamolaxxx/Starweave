package com.mola.cmd.proxy.app.acp.acpclient;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mola.cmd.proxy.app.acp.AcpRobotParam;
import com.mola.cmd.proxy.app.acp.acpclient.agent.KiroCliAgentProvider;
import com.mola.cmd.proxy.app.acp.acpclient.context.ConversationHistoryManager;
import com.mola.cmd.proxy.app.acp.acpclient.listener.AcpResponseListener;
import com.mola.cmd.proxy.app.acp.action.CmdProxyControlServer;
import com.mola.cmd.proxy.app.acp.action.CmdProxyMcpHttpHandler;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class KiroV3ProtocolTest {
    private static final String SESSION = "kiro-session";
    private static final String MODEL = "claude-haiku-4.5";

    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @Test(timeout = 30000)
    public void selectsConfiguredModelBeforePromptAndAfterLoadingNonEmptySession() throws Exception {
        Path workspace = temporary.newFolder().toPath();
        try (CmdProxyControlServer control = new CmdProxyControlServer()) {
            control.start();
            try (AcpClient client = client(workspace, " " + MODEL + " ", "v3")) {
                CountDownLatch ready = new CountDownLatch(1);
                AtomicInteger compactions = new AtomicInteger();
                client.setGlobalListener(new AcpResponseListener() {
                    @Override public void onMessage(String text) { }
                    @Override public void onToolCall(String id, String title, String status, JsonObject update) { }
                    @Override public void onComplete(String text) { }
                    @Override public void onError(Exception error) { throw new AssertionError(error); }
                    @Override public void onCompactionEvent(String type, String provider) {
                        assertEquals("COMPACTION_COMPLETED", type);
                        compactions.incrementAndGet();
                    }
                });
                client.setAfterTurnReady(ready::countDown);
                client.start();
                assertEquals(SESSION, client.getSessionId());
                client.send("first turn", null);
                assertTrue(ready.await(10, TimeUnit.SECONDS));
                assertEquals(1, client.getHistoryManager().getTurnCount());
                assertEquals(37.5, client.getContextUsagePercentage(), 0.01);
                assertEquals(1, compactions.get());
            }
            try (AcpClient client = client(workspace, MODEL, "v3")) {
                client.setTargetRestoreSessionId(SESSION);
                client.start();
                assertTrue(client.isRestoredSession());
                assertEquals(SESSION, client.getSessionId());
                assertEquals(1, client.getHistoryManager().getTurnCount());
            }
        }
        assertEquals(Arrays.asList(
                "launch --agent-engine v3", "initialize", "session/new",
                "session/set_config_option " + MODEL, "session/prompt", "eof",
                "launch --agent-engine v3", "initialize", "session/load", "session/set_config_option " + MODEL, "eof"),
                Files.readAllLines(workspace.resolve("trace")));
    }

    @Test(timeout = 30000)
    public void blankModelKeepsProviderDefault() throws Exception {
        Path workspace = temporary.newFolder().toPath();
        try (CmdProxyControlServer control = new CmdProxyControlServer();
             AcpClient client = client(workspace, " ")) {
            control.start();
            client.start();
            assertEquals(AbstractAcpClient.State.READY, client.getState());
        }
        assertEquals(Arrays.asList("initialize", "session/new", "eof"),
                Files.readAllLines(workspace.resolve("trace")));
    }

    @Test(timeout = 30000)
    public void selectsModelThroughStandardConfigOptionWithCliDefaultEngine() throws Exception {
        Path workspace = temporary.newFolder().toPath();
        try (CmdProxyControlServer control = new CmdProxyControlServer();
             AcpClient client = client(workspace, MODEL)) {
            control.start();
            client.start();
            assertEquals(AbstractAcpClient.State.READY, client.getState());
        }
        assertEquals(Arrays.asList("initialize", "session/new", "session/set_config_option " + MODEL, "eof"),
                Files.readAllLines(workspace.resolve("trace")));
    }

    @Test(timeout = 30000)
    public void fallsBackToLegacyModelMethodWhenStandardMethodIsMissing() throws Exception {
        Path workspace = temporary.newFolder().toPath();
        try (CmdProxyControlServer control = new CmdProxyControlServer();
             AcpClient client = client(workspace, MODEL, "v2")) {
            control.start();
            client.start();
            assertEquals(AbstractAcpClient.State.READY, client.getState());
        }
        assertEquals(Arrays.asList("launch --agent-engine v2", "initialize", "session/new",
                        "session/set_config_option " + MODEL, "session/set_model " + MODEL, "eof"),
                Files.readAllLines(workspace.resolve("trace")));
    }

    @Test(timeout = 30000)
    public void rejectedModelFailsStartupAndClosesKiro() throws Exception {
        Path workspace = temporary.newFolder().toPath();
        try (CmdProxyControlServer control = new CmdProxyControlServer();
             AcpClient client = client(workspace, "missing-model")) {
            control.start();
            IOException error = assertThrows(IOException.class, client::start);
            assertTrue(error.getMessage().contains("Unknown model"));
            assertEquals(AbstractAcpClient.State.ERROR, client.getState());
            assertNull(client.process);
            assertEquals(Arrays.asList("initialize", "session/new", "session/set_config_option missing-model", "eof"),
                    Files.readAllLines(workspace.resolve("trace")));
        }
    }

    private AcpClient client(Path workspace, String model) {
        return client(workspace, model, null);
    }

    private AcpClient client(Path workspace, String model, String engine) {
        AcpRobotParam robot = new AcpRobotParam();
        robot.setModel(model);
        robot.setKiroAgentEngine(engine);
        KiroCliAgentProvider provider = new KiroCliAgentProvider(
                Paths.get(System.getProperty("java.home"), "bin", "java").toString(),
                new String[]{"-cp", System.getProperty("java.class.path"), FakeKiro.class.getName()}) {
            @Override public Process startPreparedProcess(ProcessBuilder builder, String path, AcpRobotParam param)
                    throws IOException {
                return builder.directory(workspace.toFile()).start();
            }

            @Override public List<Path> getMcpConfigPaths(String path) {
                return Collections.emptyList();
            }
        };
        AcpClientIdentity identity = AcpClientIdentity.main("kiro-test", "kiro-test", "kiro-test");
        ConversationHistoryManager history = new ConversationHistoryManager(identity, workspace.resolve("history"));
        return new AcpClient(provider, workspace.toString(), identity, robot, history);
    }

    public static final class FakeKiro {
        public static void main(String[] args) throws Exception {
            boolean legacy = Arrays.equals(args, new String[]{"--agent-engine", "v2"});
            if (args.length != 0) {
                assertTrue(legacy || Arrays.equals(args, new String[]{"--agent-engine", "v3"}));
                trace("launch " + String.join(" ", args));
            }
            try (BufferedReader input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
                String selectedModel = "auto";
                String line;
                while ((line = input.readLine()) != null) {
                    JsonObject request = JsonParser.parseString(line).getAsJsonObject();
                    String method = request.get("method").getAsString();
                    JsonObject params = request.getAsJsonObject("params");
                    JsonObject response = new JsonObject();
                    response.addProperty("jsonrpc", "2.0");
                    response.add("id", request.get("id"));
                    JsonObject result = new JsonObject();
                    response.add("result", result);
                    String traceEntry = method;
                    switch (method) {
                        case "initialize":
                            assertTrue(params.getAsJsonObject("clientCapabilities").getAsJsonObject("session")
                                    .has("compaction"));
                            result.addProperty("protocolVersion", 1);
                            break;
                        case "session/new":
                            requireHarnessMcp(params);
                            if (!legacy) requireUnknownRequestError(input, request.get("id").getAsString());
                            result.addProperty("sessionId", SESSION);
                            break;
                        case "session/load":
                            requireSession(params);
                            requireHarnessMcp(params);
                            requireUnknownRequestError(input, request.get("id").getAsString());
                            emitChunk();
                            break;
                        case "session/set_model":
                            requireSession(params);
                            String requestedModel = params.get("modelId").getAsString();
                            traceEntry += " " + requestedModel;
                            assertTrue("Legacy model request sent to Kiro V3", legacy);
                            assertEquals(MODEL, requestedModel);
                            selectedModel = requestedModel;
                            break;
                        case "session/set_config_option":
                            requireSession(params);
                            assertEquals("model", params.get("configId").getAsString());
                            String value = params.get("value").getAsString();
                            traceEntry += " " + value;
                            if (legacy) {
                                setError(response, -32601, "Method not found");
                            } else if (!MODEL.equals(value)) {
                                setError(response, -32602, "Unknown model");
                            } else {
                                selectedModel = value;
                                result.add("configOptions", JsonParser.parseString(
                                        "[{\"id\":\"model\",\"category\":\"model\",\"currentValue\":\"" + value + "\"}]"));
                            }
                            break;
                        case "session/prompt":
                            requireSession(params);
                            if (!MODEL.equals(selectedModel)) throw new IllegalStateException("Model was not selected");
                            String prompt = params.getAsJsonArray("prompt").get(0).getAsJsonObject().get("text").getAsString();
                            assertTrue(prompt.contains("先调用 tool_search"));
                            assertTrue(prompt.contains("acp-harness-runtime::memory_read"));
                            assertTrue(prompt.contains("query"));
                            emitUpdate("{\"sessionUpdate\":\"available_commands_update\",\"availableCommands\":[]}");
                            requireUnknownRequestError(input, request.get("id").getAsString());
                            requirePermissionResponse(input);
                            emitUpdate("{\"sessionUpdate\":\"session_info_update\",\"_meta\":{\"kiro\":{"
                                    + "\"kind\":\"summarization_started\"}}}");
                            emitUpdate("{\"sessionUpdate\":\"compaction_update\",\"status\":\"in_progress\"}");
                            emitUpdate("{\"sessionUpdate\":\"session_info_update\",\"_meta\":{\"kiro\":{"
                                    + "\"kind\":\"summarization_completed\"}}}");
                            emitUpdate("{\"sessionUpdate\":\"compaction_update\",\"status\":\"completed\"}");
                            emitUpdate("{\"sessionUpdate\":\"usage_update\",\"used\":10,\"size\":100}");
                            emitUpdate("{\"sessionUpdate\":\"session_info_update\",\"_meta\":{\"kiro\":{"
                                    + "\"kind\":\"context_usage\",\"usagePercentage\":37.5}}}");
                            emitChunk();
                            result.addProperty("stopReason", "end_turn");
                            break;
                        default:
                            trace(method);
                            throw new IllegalArgumentException("Unsupported method " + method);
                    }
                    trace(traceEntry);
                    System.out.println(response);
                }
            }
            trace("eof");
        }

        private static void setError(JsonObject response, int code, String message) {
            response.remove("result");
            JsonObject error = new JsonObject();
            error.addProperty("code", code);
            error.addProperty("message", message);
            response.add("error", error);
        }

        private static void requireHarnessMcp(JsonObject params) {
            for (JsonElement element : params.getAsJsonArray("mcpServers")) {
                JsonObject server = element.getAsJsonObject();
                if (CmdProxyMcpHttpHandler.SERVER_NAME.equals(server.get("name").getAsString())) {
                    assertEquals("http", server.get("type").getAsString());
                    assertEquals(CmdProxyMcpHttpHandler.AUTH_SESSION_HEADER,
                            server.getAsJsonArray("headers").get(0).getAsJsonObject().get("name").getAsString());
                    return;
                }
            }
            fail("Missing ACP harness MCP server");
        }

        private static void requireUnknownRequestError(BufferedReader input, String id) throws IOException {
            System.out.println("{\"jsonrpc\":\"2.0\",\"id\":" + id
                    + ",\"method\":\"_kiro/userInput\",\"params\":{}}");
            JsonObject response = JsonParser.parseString(input.readLine()).getAsJsonObject();
            assertEquals(id, response.get("id").getAsString());
            assertEquals(-32601, response.getAsJsonObject("error").get("code").getAsInt());
        }

        private static void requirePermissionResponse(BufferedReader input) throws IOException {
            System.out.println("{\"jsonrpc\":\"2.0\",\"id\":\"permission\",\"method\":\"session/request_permission\","
                    + "\"params\":{\"options\":[{\"kind\":\"allow_always\",\"optionId\":\"always\"},"
                    + "{\"kind\":\"allow_once\",\"optionId\":\"once\"}],\"_meta\":{\"kiro\":{\"consent\":{}}}}}");
            JsonObject response = JsonParser.parseString(input.readLine()).getAsJsonObject();
            assertEquals("permission", response.get("id").getAsString());
            assertEquals("once", response.getAsJsonObject("result").getAsJsonObject("outcome")
                    .get("optionId").getAsString());
        }

        private static void requireSession(JsonObject params) {
            if (!SESSION.equals(params.get("sessionId").getAsString())) {
                throw new IllegalArgumentException("Wrong session");
            }
        }

        private static void emitChunk() {
            emitUpdate("{\"sessionUpdate\":\"agent_message_chunk\","
                    + "\"content\":{\"type\":\"text\",\"text\":\"first reply\"}}");
        }

        private static void emitUpdate(String update) {
            System.out.println("{\"jsonrpc\":\"2.0\",\"method\":\"session/update\",\"params\":{\"sessionId\":\""
                    + SESSION + "\",\"update\":" + update + "}}");
        }

        private static void trace(String entry) throws IOException {
            Files.write(Paths.get("trace"), Collections.singletonList(entry),
                    StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        }
    }
}
