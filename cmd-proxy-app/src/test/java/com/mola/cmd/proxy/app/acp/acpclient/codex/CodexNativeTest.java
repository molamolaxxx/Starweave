package com.mola.cmd.proxy.app.acp.acpclient.codex;

import com.google.gson.*;
import com.mola.cmd.proxy.app.acp.acpclient.agent.*;
import com.mola.cmd.proxy.app.acp.acpclient.agent.AgentProvider.PermissionPolicy;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
import static com.mola.cmd.proxy.app.acp.acpclient.codex.Json.*;

public class CodexNativeTest {
    @Test public void onlyEmptyMcpFormsCanBeApprovedAutomatically() {
        JsonObject schema = obj("type","object","properties",obj());
        JsonObject meta = obj("codex_approval_kind","mcp_tool_call","persist","session");
        JsonObject req = obj("id",19,"method","mcpServer/elicitation/request",
                "params",obj("mode","form","requestedSchema",schema,"_meta",meta));
        assertEquals("cancel",str(child(CodexAppServerTransport.approval(req,PermissionPolicy.REJECT),"result"),"action"));
        JsonObject allow = child(CodexAppServerTransport.approval(req,PermissionPolicy.ALLOW_ALWAYS),"result");
        assertEquals("accept",str(allow,"action"));
        assertEquals("session",str(child(allow,"_meta"),"persist"));
        schema.add("properties",obj("name",obj("type","string")));
        assertEquals("cancel",str(child(CodexAppServerTransport.approval(req,PermissionPolicy.ALLOW_ALWAYS),"result"),"action"));
    }

    @Test public void toolsRetainStartFieldsAndCompactionEndsOnlyOnce() {
        CodexEvents events = new CodexEvents();
        JsonObject file = obj("type","fileChange","id","f");
        events.update("item/started",obj("item",file));
        JsonArray changes = new JsonArray();
        changes.add(obj("path","a.txt","kind",obj("type","update","move_path","b.txt"),"diff","@@ -1 +1 @@\n-a\n+b"));
        events.update("item/fileChange/patchUpdated",obj("itemId","f","changes",changes));
        JsonObject done = events.update("item/completed",obj("item",file));
        assertEquals(2,array(done,"locations").size());
        assertEquals(changes,child(done,"rawOutput").get("changes"));
        assertTrue(done.get("content").toString().contains("+b"));
        JsonObject action = obj("type","mcpToolCall","server","acp-harness-runtime","tool","talk_to","id","m",
                "arguments",obj("agent","test"));
        events.update("item/started",obj("item",action));
        JsonObject progress = events.update("item/mcpToolCall/progress",obj("itemId","m","message","message"));
        assertTrue(progress.get("_meta").toString().contains("talk_to"));
        JsonObject end = events.update("item/completed",obj("item",obj("type","mcpToolCall","id","m","result",obj())));
        assertEquals("test",str(child(child(end,"rawInput"),"arguments"),"agent"));
        JsonObject compact = obj("item",obj("type","contextCompaction"));
        events.update("item/started",compact);
        assertTrue(events.compacting());
        assertNotNull(events.update("thread/compacted",obj()));
        assertNull(events.update("item/completed",compact));
        assertFalse(events.compacting());
    }

    @Test(timeout=15000) public void loginFallbackAndSessionSettings() throws Exception {
        ProcessBuilder pb = new ProcessBuilder(Paths.get(System.getProperty("java.home"),"bin","java").toString(),
                "-cp",System.getProperty("java.class.path"),FakeServer.class.getName(),"login");
        pb.redirectError(ProcessBuilder.Redirect.INHERIT);
        try (CodexAppServerTransport t = new CodexAppServerTransport(pb,PermissionPolicy.REJECT)) {
            BufferedReader in = new BufferedReader(new InputStreamReader(t.input(),"UTF-8"));
            send(t,1,"initialize",obj());
            assertTrue(read(in).toString().contains("chatgpt"));
            send(t,2,"session/new",obj());
            assertTrue(read(in).has("error"));
            send(t,3,"authenticate",obj("methodId","chatgpt"));
            assertTrue(read(in).has("result"));
            send(t,4,"session/new",obj());
            assertEquals("thread",str(child(read(in),"result"),"sessionId"));
            send(t,5,"session/set_config_option",obj("sessionId","thread","configId","model","value","astra[medium]"));
            assertTrue(read(in).toString().contains("astra[medium]"));
            send(t,6,"session/prompt",obj("sessionId","thread","prompt",new JsonArray()));
            assertTrue(read(in).toString().contains("hello"));
            assertTrue(read(in).toString().contains("end_turn"));
        }
    }

    @Test public void terminalUpdatesAndUnfinishedToolCleanup() {
        CodexEvents events = new CodexEvents();
        JsonObject cmd = obj("type","commandExecution","id","cmd","command","shell wrapper","cwd","/work",
                "commandActions",JsonParser.parseString("[{\"type\":\"unknown\",\"command\":\"pwd\"}]"));
        JsonObject start = events.update("item/started",obj("item",cmd));
        assertEquals("pwd",str(start,"title"));
        assertEquals("cmd",str(child(child(start,"_meta"),"terminal_info"),"terminal_id"));
        JsonObject delta = events.update("item/commandExecution/outputDelta",obj("itemId","cmd","delta","/work"));
        assertEquals("/work",str(child(child(delta,"_meta"),"terminal_output_delta"),"data"));
        cmd.addProperty("aggregatedOutput","/work");
        cmd.addProperty("exitCode",0);
        JsonObject end = events.update("item/completed",obj("item",cmd));
        assertFalse(child(end,"_meta").has("terminal_output_delta"));
        assertEquals("0",str(child(child(end,"_meta"),"terminal_exit"),"exit_code"));
        assertNull(events.update("item/completed",obj("item",cmd)));
        events.update("item/started",obj("item",obj("id","child","type","subAgentActivity",
                "agentPath","/root/reviewer","kind","started")));
        JsonArray remaining = new JsonArray();
        events.finishTools(remaining::add);
        events.finishTools(remaining::add);
        assertEquals(1,remaining.size());
        assertEquals("Start subagent reviewer",str(remaining.get(0).getAsJsonObject(),"title"));
        assertEquals("failed",str(remaining.get(0).getAsJsonObject(),"status"));
    }

    @Test public void catalogDefaultIsSelectedByFlag() {
        CodexModels models = new CodexModels();
        JsonArray data = new JsonArray();
        data.add(obj("id","first","isDefault",false));
        models.add(data);
        assertEquals("",models.defaultModel());
        data.add(obj("id","default","isDefault",true));
        models.add(data);
        assertEquals("default",models.defaultModel());
    }

    @Test public void separateRoutes() {
        AgentProviderRouter router = AgentProviderRouter.getInstance();
        AgentProvider direct = router.resolve("codex");
        assertEquals(CodexNativeProvider.class,direct.getClass());
        assertEquals(CodexAcpProvider.class,router.resolve("CODEX_ACP").getClass());
        assertTrue(direct.acceptsLocalMedia());
        assertFalse(direct.hasFallbackCommand());
        assertArrayEquals(new String[]{"app-server"},direct.getArgs());
        assertFalse(router.resolve("CODEX_ACP").acceptsLocalMedia());
    }

    @Test public void mixedInputsUseOriginalPathsAndRespectModel() throws Exception {
        Path file = Files.createTempFile("audio", ".wav");
        try {
            JsonArray blocks = new JsonArray();
            blocks.add(obj("type","text","text","listen"));
            blocks.add(obj("type","localAudio","path",file.toString()));
            blocks.add(obj("type","localImage","path",file.toString()));
            CodexModels models = new CodexModels();
            models.add(JsonParser.parseString("[{\"id\":\"m\",\"inputModalities\":[\"text\",\"image\",\"audio\"]}]").getAsJsonArray());
            assertEquals("m",models.entries().get(0).name);
            JsonArray inputs = CodexInputs.prompt(blocks,models,"m");
            assertEquals(3,inputs.size());
            assertEquals(blocks.get(1),inputs.get(1));
            assertEquals(blocks.get(2),inputs.get(2));
            assertFalse(CodexInputs.prompt(blocks,models,"other").toString().contains("localAudio"));
        } finally { Files.delete(file); }
    }

    @Test public void mcpHeadersAndEnvironmentRemainPerSession() throws Exception {
        JsonArray servers = JsonParser.parseString("[{\"name\":\"s\",\"command\":\"test\",\"env\":[{\"name\":\"X\",\"value\":\"1\"}]},"
                +"{\"name\":\"h\",\"type\":\"http\",\"url\":\"http://localhost\",\"headers\":[{\"name\":\"auth\",\"value\":\"token\"}]}]").getAsJsonArray();
        JsonObject cfg = CodexInputs.mcp(servers);
        assertEquals("1",str(child(child(cfg,"s"),"env"),"X"));
        assertEquals("token",str(child(child(cfg,"h"),"http_headers"),"auth"));
        assertEquals(0,CodexInputs.mcp(new JsonArray()).size());
    }

    @Test public void approvalsRespectPolicy() {
        JsonObject req = obj("id","test","method","item/commandExecution/requestApproval");
        assertEquals("decline",str(child(CodexAppServerTransport.approval(req,PermissionPolicy.REJECT),"result"),"decision"));
        assertEquals("accept",str(child(CodexAppServerTransport.approval(req,PermissionPolicy.ALLOW_ONCE),"result"),"decision"));
    }

    @Test public void itemsAndUsage() {
        CodexEvents e = new CodexEvents();
        JsonObject tool = obj("item",obj("type","mcpToolCall","server","harness","tool","test","id","a","arguments",obj("x",2)));
        assertEquals("harness: test",str(e.update("item/started",tool),"title"));
        assertEquals("completed",str(e.update("item/completed",tool),"status"));
        JsonObject compaction = obj("item",obj("type","contextCompaction"));
        assertEquals("compaction_update",str(e.update("item/started",compaction),"sessionUpdate"));
        JsonObject usage = e.update("thread/tokenUsage/updated",obj("tokenUsage",obj(
                "last",obj("totalTokens",13),"modelContextWindow",100)));
        assertEquals(13,usage.get("used").getAsInt());
    }

    @Test(timeout=15000) public void bidirectionalRpcResumeCancelAndStreaming() throws Exception {
        ProcessBuilder pb = new ProcessBuilder(Paths.get(System.getProperty("java.home"),"bin","java").toString(),
                "-cp",System.getProperty("java.class.path"),FakeServer.class.getName());
        pb.redirectError(ProcessBuilder.Redirect.INHERIT);
        try (CodexAppServerTransport t = new CodexAppServerTransport(pb,PermissionPolicy.REJECT)) {
            BufferedReader in = new BufferedReader(new InputStreamReader(t.input(),"UTF-8"));
            send(t,1,"initialize",obj());
            assertTrue(read(in).has("result"));
            send(t,2,"session/load",obj("sessionId","thread","cwd","."));
            assertEquals("thread",str(child(read(in),"result"),"sessionId"));
            JsonObject params = obj("sessionId","thread","prompt",new JsonArray());
            send(t,3,"session/prompt",params);
            assertTrue(read(in).toString().contains("hello"));
            assertEquals("end_turn",str(child(read(in),"result"),"stopReason"));
            send(t,4,"session/prompt",params);
            send(t,5,"session/steer",params);
            assertEquals(5,read(in).get("id").getAsInt());
            send(t,null,"session/cancel",params);
            assertEquals("cancelled",str(child(read(in),"result"),"stopReason"));
            send(t,6,"session/prompt",params);
            assertTrue(read(in).toString().contains("failure"));
            send(t,7,"session/prompt",params);
            assertTrue(read(in).has("error"));
        }
    }
    private void send(CodexAppServerTransport t, Integer id, String method, JsonObject params) throws Exception {
        t.output().write((obj("method",method,"params",params,"id",id)+"\n").getBytes("UTF-8"));
        t.output().flush();
    }
    private static JsonObject read(BufferedReader in) throws IOException {
        return JsonParser.parseString(in.readLine()).getAsJsonObject();
    }
    public static class FakeServer {
        public static void main(String[] args) throws Exception {
            BufferedReader in = new BufferedReader(new InputStreamReader(System.in,"UTF-8"));
            int turns = 0;
            for (;;) {
                String line = in.readLine();
                if (line == null) return;
                JsonObject r = JsonParser.parseString(line).getAsJsonObject();
                String method = str(r,"method");
                JsonObject answer = obj();
                switch (method) {
                    case "initialized": continue;
                    case "initialize": case "model/list": break;
                    case "account/read": answer = obj("requiresOpenaiAuth",args.length>0);break;
                    case "account/login/start":
                        System.out.println(obj("method","account/login/completed","params",obj("loginId","login","success",true)));
                        answer = obj("loginId","login","authUrl","https://example.invalid/login");break;
                    case "config/read":
                        assertEquals(".",str(child(r,"params"),"cwd"));
                        answer = obj("config",obj("model","home-default","model_reasoning_effort","high"));
                        break;
                    case "thread/resume":
                        assertEquals("home-default",str(child(r,"params"),"model"));
                        answer = obj("thread",obj("id","thread"),"model","old-model","reasoningEffort","low");
                        break;
                    case "thread/start":
                        answer = obj("thread",obj("id","thread"),"model","m"); break;
                    case "turn/start":
                        if (args.length==0) {
                            assertEquals("home-default",str(child(r,"params"),"model"));
                            assertEquals("high",str(child(r,"params"),"effort"));
                        } else {
                            assertEquals("astra",str(child(r,"params"),"model"));
                            assertEquals("medium",str(child(r,"params"),"effort"));
                        }
                        turns++;
                        if (turns == 4) return;
                        System.out.println(obj("method","item/fileChange/requestApproval","id",82,"params",obj()));
                        assertEquals("decline",str(child(read(in),"result"),"decision"));
                        answer = obj("turn",obj("id","t"+turns)); break;
                    case "turn/steer":
                        assertEquals("t2",str(child(r,"params"),"expectedTurnId"));break;
                    case "turn/interrupt": break;
                    default: throw new AssertionError(method);
                }
                System.out.println(obj("id",r.get("id"),"result",answer));
                if (method.equals("turn/start") && turns == 1) {
                    System.out.println(obj("method","item/agentMessage/delta","params",obj("threadId","thread","turnId","t1","itemId","a","delta","hello")));
                    System.out.println(obj("method","item/completed","params",obj("threadId","thread","turnId","t1",
                            "item",obj("id","a","type","agentMessage","text","hello"))));
                }
                if (method.equals("turn/interrupt") || method.equals("turn/start") && turns != 2) {
                    System.out.println(obj("method","turn/completed","params",obj("threadId","thread","turn",obj(
                            "id","t"+turns,"status",turns==1?"completed":turns==2?"interrupted":"failed","error",obj("message","failure")))));
                }
            }
        }
    }
}
