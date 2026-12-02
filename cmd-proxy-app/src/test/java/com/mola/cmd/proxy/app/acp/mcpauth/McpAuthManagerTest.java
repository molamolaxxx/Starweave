package com.mola.cmd.proxy.app.acp.mcpauth;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.*;

public class McpAuthManagerTest {

    @Test
    public void protectedServerUsesCurrentWeComUserAndExactTurnCleanup() throws Exception {
        Path dir = Files.createTempDirectory("mcp-auth-test");
        McpAuthManager manager = new McpAuthManager(dir.resolve("config.json"));
        String session = manager.createSession("client-1");

        JSONObject registration = new JSONObject();
        registration.put("authSessionId", session);
        registration.put("serverId", "server-1");
        registration.put("name", "Server One");
        registration.put("tools", array("restricted", "public"));
        assertTrue(manager.register(registration).getBooleanValue("success"));

        JSONObject policy = new JSONObject();
        policy.put("serverId", "server-1");
        policy.put("authEnabled", true);
        JSONArray allowed = new JSONArray();
        allowed.add("user-a");
        policy.put("allowedPrincipalIds", allowed);
        policy.put("expectedVersion", manager.serverSnapshot().getJSONObject(0).getString("editVersion"));
        assertEquals("REQUIRED_TOOLS_MISSING", manager.updatePolicyVersioned(policy).getString("code"));
        policy.put("requiredToolNames", array("unknown"));
        assertEquals("UNKNOWN_TOOL", manager.updatePolicyVersioned(policy).getString("code"));
        policy.put("requiredToolNames", array("restricted"));
        assertTrue(manager.updatePolicyVersioned(policy).getBooleanValue("success"));
        policy.put("allowedPrincipalIds", new JSONArray());
        assertThrows(com.mola.cmd.proxy.app.utils.ConfigVersion.Conflict.class,
                () -> manager.updatePolicyVersioned(policy));

        JSONObject check = new JSONObject();
        check.put("authSessionId", session);
        check.put("serverId", "server-1");
        JSONObject noWeComUser = manager.check(check);
        assertTrue(noWeComUser.getBooleanValue("allowed"));
        assertEquals("NO_PRINCIPAL_ALLOWED", noWeComUser.getString("code"));

        AuthPrincipalContext first = new AuthPrincipalContext(
                "user-a", "Alice", "WECOM", "wecom-main");
        manager.bind(session, first, "turn-a");
        JSONObject allowedResult = manager.check(check);
        assertTrue(allowedResult.getBooleanValue("allowed"));
        assertEquals("user-a", allowedResult.getString("principalId"));

        AuthPrincipalContext second = new AuthPrincipalContext(
                "user-b", "Bob", "WECOM", "wecom-main");
        manager.bind(session, second, "turn-b");
        manager.unbind(session, "turn-a");
        JSONObject denied = manager.check(check);
        assertFalse(denied.getBooleanValue("allowed"));
        assertEquals("PRINCIPAL_NOT_ALLOWED", denied.getString("code"));
        assertEquals("user-b", denied.getString("principalId"));

        check.put("toolName", "public");
        assertEquals("TOOL_AUTH_NOT_REQUIRED", manager.check(check).getString("code"));
        check.put("toolName", "restricted");
        assertFalse(manager.check(check).getBooleanValue("allowed"));
        check.put("toolName", "unregistered");
        assertFalse(manager.check(check).getBooleanValue("allowed"));
        check.remove("toolName");

        manager.unbind(session, "turn-b");
        JSONObject afterWeComTurn = manager.check(check);
        assertTrue(afterWeComTurn.getBooleanValue("allowed"));
        assertEquals("NO_PRINCIPAL_ALLOWED", afterWeComTurn.getString("code"));

        manager.recordPrincipal(first, "收到第一条消息");
        manager.recordPrincipal(first, "收到最新消息");
        McpAuthManager reloaded = new McpAuthManager(dir.resolve("config.json"));
        assertEquals("收到最新消息", reloaded.principalSnapshot().getJSONObject(0).getString("lastMessagePreview"));
        JSONObject saved = reloaded.serverSnapshot().getJSONObject(0);
        assertEquals(array("restricted"), saved.getJSONArray("requiredToolNames"));
        assertEquals(2, saved.getJSONArray("tools").size());
        assertFalse(saved.getBooleanValue("online"));
    }

    private static JSONArray array(String... values) {
        JSONArray result = new JSONArray();
        java.util.Collections.addAll(result, values);
        return result;
    }

    @Test
    public void legacyEnabledPolicyStillProtectsEveryTool() throws Exception {
        Path config = Files.createTempDirectory("mcp-auth-legacy").resolve("config.json");
        Files.write(config, ("{\"servers\":[{\"serverId\":\"legacy\",\"name\":\"Legacy\","
                + "\"authEnabled\":true,\"allowedPrincipalIds\":[]}]} ")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        McpAuthManager manager = new McpAuthManager(config);
        String session = manager.createSession("legacy-test");
        JSONObject request = new JSONObject();
        request.put("authSessionId", session);
        request.put("serverId", "legacy");
        request.put("name", "Legacy");
        request.put("tools", array("read", "write"));
        assertTrue(manager.register(request).getBooleanValue("success"));
        manager.bind(session, new AuthPrincipalContext("outside", "Outside", "WECOM", "test"), "turn");
        request.put("toolName", "read");
        assertEquals("PRINCIPAL_NOT_ALLOWED", manager.check(request).getString("code"));
        request.put("toolName", "write");
        assertEquals("PRINCIPAL_NOT_ALLOWED", manager.check(request).getString("code"));
    }

    @Test
    public void unprotectedServerAllowsWithoutChannelIdentity() throws Exception {
        McpAuthManager manager = new McpAuthManager(
                Files.createTempDirectory("mcp-auth-open").resolve("config.json"));
        String session = manager.createSession("client-1");
        JSONObject registration = new JSONObject();
        registration.put("authSessionId", session);
        registration.put("serverId", "open-server");
        registration.put("name", "Open Server");
        registration.put("tools", new JSONArray());
        manager.register(registration);

        JSONObject check = new JSONObject();
        check.put("authSessionId", session);
        check.put("serverId", "open-server");
        JSONObject result = manager.check(check);
        assertTrue(result.getBooleanValue("allowed"));
        assertEquals("AUTH_DISABLED", result.getString("code"));
    }
}
