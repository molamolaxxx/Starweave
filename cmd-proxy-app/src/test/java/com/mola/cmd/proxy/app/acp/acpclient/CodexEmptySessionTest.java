package com.mola.cmd.proxy.app.acp.acpclient;

import com.google.gson.JsonObject;
import com.mola.cmd.proxy.app.acp.AcpRobotParam;
import com.mola.cmd.proxy.app.acp.acpclient.agent.CodexNativeProvider;
import com.mola.cmd.proxy.app.acp.acpclient.context.ConversationHistoryManager;
import com.mola.cmd.proxy.app.acp.mcpauth.McpAuthManager;
import org.junit.Before;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.*;
import java.nio.file.*;
import java.util.UUID;

import static org.junit.Assert.*;

public class CodexEmptySessionTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();
    private final AcpClientIdentity identity = AcpClientIdentity.starweave(
            "group", "transport", "starweave/group", "owner", "robot");

    private final java.util.List<Client> clients = new java.util.ArrayList<>();
    private String previousUrl;

    @Before public void setupMcp() {
        previousUrl = McpAuthManager.getInstance().getBaseUrl();
        McpAuthManager.getInstance().setBaseUrl("http://127.0.0.1:1");
    }

    @After public void restoreMcp() {
        for (Client client : clients) McpAuthManager.getInstance().removeSession(client.getAuthSessionId());
        McpAuthManager.getInstance().setBaseUrl(previousUrl);
    }

    private Client client() {
        Client client = new Client(identity, temporary.getRoot().toPath());
        clients.add(client);
        return client;
    }

    private static final class Client extends AcpClient {
        int starts;
        String error = "no rollout found for thread id ";
        boolean failNew;

        Client(AcpClientIdentity identity, Path root) {
            super(new CodexNativeProvider(), root.toString(), identity, new AcpRobotParam(),
                    new ConversationHistoryManager(identity, root));
        }

        @Override protected void startRuntimeSession() throws IOException {
            createSession();
            state.set(State.READY);
        }

        @Override protected void sendJson(JsonObject request) throws IOException {
            JsonObject response = new JsonObject();
            response.add("id", request.get("id"));
            JsonObject body = new JsonObject();
            String method = request.get("method").getAsString();
            if ("session/new".equals(method)) {
                starts++;
                if (failNew) throw new IOException("start failed");
                body.addProperty("sessionId", UUID.randomUUID().toString());
                response.add("result", body);
            } else {
                assertEquals("session/load", method);
                if (error == null) response.add("result", body);
                else {
                    body.addProperty("code", -32600);
                    body.addProperty("message", error + request.getAsJsonObject("params").get("sessionId").getAsString());
                    response.add("error", body);
                }
            }
            reader = new BufferedReader(new StringReader(response.toString()));
        }

        void expectFailure(String original) {
            try {
                createSession();
                fail("unexpected fallback");
            } catch (IOException expected) {
                assertEquals(original, getHistoryManager().findLatestSessionId());
            }
        }
    }

    @Test public void repeatedColdStartsOnlyReplaceUnusedThreads() throws Exception {
        Client first = client();
        first.createSession();
        Client second = client();
        second.createSession();
        assertEquals(first.getSessionId(), second.getRecreatedEmptySessionId());
        assertNotEquals(first.getSessionId(), second.getSessionId());
        assertEquals(second.getSessionId(), second.getHistoryManager().findLatestSessionId());
        Client third = client();
        third.createSession();
        assertEquals(second.getSessionId(), third.getRecreatedEmptySessionId());
        assertEquals(1, third.starts);
    }

    @Test public void reconnectRotatesOnlyTheFailedEmptyThread() throws Exception {
        Client client = client();
        client.createSession();
        String id = client.getSessionId();
        java.util.List<String> rotations = new java.util.ArrayList<>();
        client.setSessionRotationListener((oldId, next) -> rotations.add(oldId + "/" + next));
        client.state.set(AbstractAcpClient.State.ERROR);
        assertTrue(client.prepareForMessage());
        assertEquals(java.util.Collections.singletonList(id + "/" + client.getSessionId()), rotations);
        assertNotEquals(id, client.getSessionId());
    }

    @Test public void successfulResumeRevokesEmptyStatus() throws Exception {
        Client first = client();
        first.createSession();
        Client resumed = client();
        resumed.error = null;
        resumed.createSession();
        assertEquals(first.getSessionId(), resumed.getSessionId());
        assertEquals(0, resumed.starts);
        client().expectFailure(first.getSessionId());
    }

    @Test public void explicitRestoreTimeoutWrongIdAndFailedStartPreserveOriginal() throws Exception {
        Client first = client();
        first.createSession();
        String id = first.getSessionId();
        Client explicit = client();
        explicit.setTargetRestoreSessionId(id);
        explicit.expectFailure(id);
        assertEquals(0, explicit.starts);
        for (String error : new String[]{"timeout ", "no rollout found for thread id other-"}) {
            Client other = client();
            other.error = error;
            other.expectFailure(id);
            assertEquals(0, other.starts);
        }
        Client broken = client();
        broken.failNew = true;
        broken.expectFailure(id);
        assertEquals(1, broken.starts);
    }

    @Test public void localTurnOverridesEvenStaleMarker() throws Exception {
        Client first = client();
        first.createSession();
        String id = first.getSessionId();
        Path file = first.getHistoryManager().getQueryNamespace().resolve(id).resolve("turn_0001.json");
        Files.write(file, new byte[]{42});
        Client next = client();
        next.setLegacyEmptySessionCheck(x -> true);
        next.expectFailure(id);
        assertEquals(0, next.starts);
        assertArrayEquals(new byte[]{42}, Files.readAllBytes(file));
    }

    @Test public void legacyThreadRequiresIndependentProof() throws Exception {
        String id = UUID.randomUUID().toString();
        client().getHistoryManager().saveLastSessionId(id);
        client().expectFailure(id);
        Client next = client();
        next.setLegacyEmptySessionCheck(id::equals);
        next.createSession();
        assertEquals(id, next.getRecreatedEmptySessionId());
        assertEquals(1, next.starts);
    }
}
