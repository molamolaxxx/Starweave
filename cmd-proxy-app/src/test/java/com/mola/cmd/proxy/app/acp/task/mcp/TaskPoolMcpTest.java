package com.mola.cmd.proxy.app.acp.task.mcp;

import com.alibaba.fastjson.*;
import com.google.gson.JsonObject;
import com.mola.cmd.proxy.app.acp.mcpauth.AuthPrincipalContext;
import com.mola.cmd.proxy.app.acp.mcpauth.McpAuthManager;
import com.mola.cmd.proxy.app.acp.task.service.TaskService;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import java.net.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

public class TaskPoolMcpTest {
    @Rule public TemporaryFolder temp=new TemporaryFolder();
    TaskService service;TaskMcpServer server;String token,endpoint;AtomicReference<Runnable> revoke=new AtomicReference<>();
    private final McpAuthManager auth = McpAuthManager.getInstance();
    private String authSession;
    JSONObject identity=JSON.parseObject("{instanceId:'instance',ownerId:'owner',surface:'STARWEAVE',agentId:'trusted',groupId:'group',robotNameSnapshot:'可信 Agent'}");
    @Before public void start()throws Exception {
        service=new TaskService(temp.newFolder().toPath(),"instance");server=new TaskMcpServer(new InetSocketAddress("127.0.0.1",0),service);server.start();endpoint="http://127.0.0.1:"+server.getPort();
        authSession = auth.createSession("task-test");
        TaskCaller caller=new TaskCaller(){public JSONObject identity(){return identity;}public String authSessionId(){return authSession;}public JSONObject claim(TaskService s,JSONObject request){return s.claim(request,identity,null);}};
        JsonObject descriptor=server.registerCaller(endpoint,caller,revoke::set);token=descriptor.getAsJsonArray("headers").get(0).getAsJsonObject().get("value").getAsString();
    }
    @After public void close(){server.close();service.close();auth.removeSession(authSession);}
    JSONObject call(String name,JSONObject args,String authorization)throws Exception {
        JSONObject request=new JSONObject();request.put("jsonrpc","2.0");request.put("id",1);request.put("method","tools/call");JSONObject params=new JSONObject();params.put("name",name);params.put("arguments",args);request.put("params",params);
        HttpURLConnection c=(HttpURLConnection)new URL(endpoint+TaskMcpServer.HTTP_PATH).openConnection();c.setConnectTimeout(2000);c.setReadTimeout(5000);c.setRequestMethod("POST");c.setDoOutput(true);c.setRequestProperty("Content-Type","application/json");if(authorization!=null)c.setRequestProperty("Authorization",authorization);
        try {try(OutputStream out=c.getOutputStream()){out.write(request.toJSONString().getBytes(StandardCharsets.UTF_8));}assertEquals(200,c.getResponseCode());try(InputStream in=c.getInputStream()){return JSON.parseObject(read(in)).getJSONObject("result");}}finally{c.disconnect();}
    }
    static String read(InputStream in)throws Exception {ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] b=new byte[4096];int n;while((n=in.read(b))!=-1)out.write(b,0,n);return new String(out.toByteArray(),StandardCharsets.UTF_8);}
    @Test public void signedPublishListClaimContinueAndIdempotentRetry()throws Exception {
        JSONObject publish=call("publish_task",JSON.parseObject("{name:'Task',contentMarkdown:'requirements',requestId:'p'}"),token);assertFalse(publish.getBooleanValue("isError"));
        JSONObject published=publish.getJSONObject("structuredContent").getJSONObject("task");assertEquals("可信 Agent",published.getString("creatorName"));assertEquals("UNCLAIMED",published.getString("assignmentState"));
        JSONObject listed=call("list_tasks",new JSONObject(),token).getJSONObject("structuredContent");assertEquals(1,listed.getLongValue("total"));assertFalse(listed.getJSONArray("items").getJSONObject(0).containsKey("contentMarkdown"));
        JSONObject args=JSON.parseObject("{requestId:'claim'}");JSONObject claim=call("claim_task",args,token).getJSONObject("structuredContent");assertTrue(claim.getBooleanValue("claimed"));assertTrue(claim.getBooleanValue("continueExecution"));assertTrue(claim.getString("instruction").contains("组织团队成员协作"));
        assertEquals("trusted",claim.getJSONObject("task").getJSONObject("assignee").getString("agentId"));assertEquals(published.getString("id"),call("claim_task",args,token).getJSONObject("structuredContent").getJSONObject("task").getString("id"));
        assertTrue(service.getRepository().claimOutbox("worker",20,System.currentTimeMillis(),30000).isEmpty());
    }
    @Test public void anonymousCannotPublishOrClaimAndModelCannotImpersonate()throws Exception {
        JSONObject args=JSON.parseObject("{name:'Task',requestId:'p'}");JSONObject failed=call("publish_task",args,null);assertTrue(failed.getBooleanValue("isError"));assertEquals("CALLER_NOT_ELIGIBLE",failed.getJSONObject("structuredContent").getString("code"));
        args.put("creatorName","forged");assertEquals("INVALID_ARGUMENT",call("publish_task",args,token).getJSONObject("structuredContent").getString("code"));assertEquals(0,service.list(new JSONObject()).getIntValue("total"));
    }

    @Test public void selectedToolsRequireTheBoundUserAndUnselectedToolsRemainAvailable() throws Exception {
        JSONObject policy = null;
        for (Object row : auth.serverSnapshot()) {
            JSONObject server = (JSONObject) row;
            if (TaskMcpServer.SERVER_NAME.equals(server.getString("serverId"))) policy = server;
        }
        assertNotNull(policy);
        assertFalse(policy.getBooleanValue("authEnabled"));
        policy.put("expectedVersion", policy.getString("editVersion"));
        policy.put("authEnabled", true);
        policy.put("requiredToolNames", JSON.parseArray("[\"publish_task\"]"));
        policy.put("allowedPrincipalIds", JSON.parseArray("[\"inside\"]"));
        JSONObject saved = auth.updatePolicyVersioned(policy);
        assertTrue(saved.toJSONString(), saved.getBooleanValue("success"));
        try {
            auth.bind(authSession, new AuthPrincipalContext("outside", "Outside", "WECOM", "test"), "turn-1");
            JSONObject args = JSON.parseObject("{name:'Task',requestId:'protected'}");
            JSONObject denied = call("publish_task", args, token);
            assertEquals("PRINCIPAL_NOT_ALLOWED", denied.getJSONObject("structuredContent").getString("code"));
            assertTrue(call("list_tasks", new JSONObject(), null).getBooleanValue("isError"));
            assertEquals(0, call("list_tasks", new JSONObject(), token).getJSONObject("structuredContent").getLongValue("total"));
            auth.bind(authSession, new AuthPrincipalContext("inside", "Inside", "WECOM", "test"), "turn-2");
            assertFalse(call("publish_task", args, token).getBooleanValue("isError"));
        } finally {
            policy.put("expectedVersion", saved.getString("editVersion"));
            policy.put("authEnabled", false);
            policy.put("requiredToolNames", new JSONArray());
            policy.put("allowedPrincipalIds", new JSONArray());
            auth.updatePolicyVersioned(policy);
        }
    }
    @Test public void noAvailableTaskIsNormalAndCredentialIsRevokedOnClose()throws Exception {
        JSONObject result=call("claim_task",JSON.parseObject("{requestId:'empty'}"),token);assertFalse(result.getBooleanValue("isError"));assertFalse(result.getJSONObject("structuredContent").getBooleanValue("claimed"));assertEquals("NO_CLAIMABLE_TASKS",result.getJSONObject("structuredContent").getString("code"));
        revoke.get().run();HttpURLConnection c=(HttpURLConnection)new URL(endpoint+TaskMcpServer.HTTP_PATH).openConnection();c.setRequestMethod("POST");c.setRequestProperty("Authorization",token);assertEquals(401,c.getResponseCode());c.disconnect();
    }

    @Test public void commentsUseTheAuthenticatedIdentityRatherThanTheDisplayName() throws Exception {
        JSONObject published = call("publish_task",
                JSON.parseObject("{name:'Task',requestId:'comment-task'}"), token)
                .getJSONObject("structuredContent").getJSONObject("task");
        String taskId = published.getString("id");
        JSONObject args = JSON.parseObject("{contentMarkdown:'Feedback',observedContentVersion:1,authorName:'Another name',requestId:'self'}");
        args.put("taskId", taskId);
        assertFalse(call("add_task_comment", args, token).getBooleanValue("isError"));
        assertTrue(service.get(taskId, new JSONObject()).getJSONArray("delivery").isEmpty());

        JSONObject other = new JSONObject(identity);
        other.put("agentId", "other");
        other.put("groupId", "other-group");
        TaskCaller commenter = new TaskCaller() {
            @Override public String authSessionId() { return authSession; }
            @Override public JSONObject identity() { return other; }
            @Override public JSONObject claim(TaskService service, JSONObject request) { throw new UnsupportedOperationException(); }
        };
        String otherToken = server.registerCaller(endpoint, commenter, hook -> {})
                .getAsJsonArray("headers").get(0).getAsJsonObject().get("value").getAsString();
        args.put("requestId", "other");
        args.put("authorName", published.getString("creatorName"));
        assertFalse(call("add_task_comment", args, otherToken).getBooleanValue("isError"));
        assertEquals("TASK_COMMENT_ADDED", service.get(taskId, new JSONObject())
                .getJSONArray("delivery").getJSONObject(0).getString("eventType"));
    }

    @Test public void taskQueriesExposeTheRecordedSessionIdsAndHistoryReferences() throws Exception {
        JSONObject source = TaskService.sessionLink("source-id", "source-ref");
        JSONObject target = TaskService.sessionLink("target-id", "target-ref");
        JSONObject task = service.publish(JSON.parseObject("{name:'Traceable',requestId:'trace'}"),
                identity, null, null, source).getJSONObject("task");
        String taskId = task.getString("id");
        service.claim(JSON.parseObject("{requestId:'claim-trace'}"), identity, null, target);
        JSONObject query = new JSONObject();
        query.put("taskId", taskId);
        JSONObject detail = call("get_task", query, token).getJSONObject("structuredContent").getJSONObject("task");
        assertEquals(source, detail.getJSONObject("sourceSession"));
        assertEquals(target, detail.getJSONObject("targetSession"));
        JSONObject item = call("list_tasks", new JSONObject(), token).getJSONObject("structuredContent")
                .getJSONArray("items").getJSONObject(0);
        assertEquals("source-id", item.getJSONObject("sourceSession").getString("session_id"));
        assertEquals("target-ref", item.getJSONObject("targetSession").getString("session_ref"));
    }
}
