package com.mola.cmd.proxy.app.acp.starweave;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.mola.cmd.proxy.app.acp.AcpRobotParam;
import com.mola.cmd.proxy.app.acp.acpclient.AcpClient;
import com.mola.cmd.proxy.app.acp.acpclient.AcpClientIdentity;
import com.mola.cmd.proxy.app.acp.acpclient.AcpClientRegistry;
import com.mola.cmd.proxy.app.acp.acpclient.MainSessionApplicationService;
import com.mola.cmd.proxy.app.acp.acpclient.PromptOptions;
import com.mola.cmd.proxy.app.acp.channel.ChannelAdapter;
import com.mola.cmd.proxy.app.acp.channel.ChannelManager;
import com.mola.cmd.proxy.app.acp.channel.model.ChannelBinding;
import com.mola.cmd.proxy.app.acp.channel.model.ChannelConfig;
import com.mola.cmd.proxy.app.acp.channel.model.ChannelOutboundTarget;
import com.mola.cmd.proxy.app.acp.channel.model.ChannelReplyRoute;
import com.mola.cmd.proxy.app.acp.channel.model.ChannelSendResult;
import com.mola.cmd.proxy.app.acp.channel.model.ChannelStatus;
import com.mola.cmd.proxy.app.acp.talkto.TalkToContextInjector;
import com.mola.cmd.proxy.app.acp.talkto.TalkToDispatcher;
import com.mola.cmd.proxy.app.acp.talkto.model.TalkToRequest;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class StarweaveSessionManagerTest {

    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void mainAndReplicaPersistObservationBeforeTheirOwnReply() throws Exception {
        AcpClientRegistry registry = registry(new FakeFactory());
        AcpRobotParam robot = robot("Robot");
        robot.setObservationEnabled(true);
        Path path = temporary.newFolder("observation-events").toPath();
        StarweaveSessionManager manager = new StarweaveSessionManager("instance-test", registry,
                name -> "Robot".equals(name) ? robot : null,
                (groupId, client, configuredRobot) -> { },
                new StarweaveSessionIndex(temporary.newFolder("observation-index")
                        .toPath().resolve("sessions.json")),
                new StarweaveSessionEventStore(64, path));
        try {
            JSONObject main = manager.open("Robot");
            JSONObject replica = manager.createReplica("Robot", "observation-replica");
            for (JSONObject target : Arrays.asList(main, replica)) {
                String groupId = target.getString("groupId");
                String sessionId = target.getString("sessionId");
                long generation = target.getLongValue("generation");
                String prompt = "<observation-events>\n事件 ID：" + groupId
                        + "\n事件 ID：second-event\n</observation-events>";
                FakeClient client = (FakeClient) registry.getClient(groupId);
                client.send("占用会话", null);
                try {
                    assertFalse(registry.sendObservation(groupId, prompt, "巡检", ""));
                } finally {
                    client.completePrompt();
                }
                client.scriptObservationReply();
                JSONArray before = manager.events(groupId, sessionId, 0);
                long cursor = before.isEmpty() ? 0
                        : before.getJSONObject(before.size() - 1).getLongValue("eventSeq");
                assertTrue(registry.sendObservation(groupId, prompt, "巡检", ""));
                List<JSONObject> turn = new ArrayList<>();
                for (int i = 0; i < 3 && turn.size() < 3; i++) {
                    JSONArray batch = manager.awaitEventBatch(groupId, sessionId, cursor,
                            generation, 5000).getJSONArray("events");
                    assertFalse("observation turn did not finish", batch.isEmpty());
                    for (int j = 0; j < batch.size(); j++) {
                        JSONObject event = batch.getJSONObject(j);
                        cursor = event.getLongValue("eventSeq");
                        turn.add(event);
                    }
                }
                assertEquals(3, turn.size());
                JSONObject input = turn.get(0);
                assertEquals("USER_MESSAGE_ACCEPTED", input.getString("type"));
                assertEquals("OBSERVATION", input.getJSONObject("payload").getString("source"));
                assertEquals(prompt, input.getJSONObject("payload").getString("content"));
                assertEquals("ASSISTANT_MESSAGE_DELTA", turn.get(1).getString("type"));
                assertEquals("TURN_COMPLETED", turn.get(2).getString("type"));
                assertEquals(input.getString("turnId"), turn.get(1).getString("turnId"));
                assertEquals("观测台 · 巡检", manager.status(groupId).getString("latestInput"));

                StarweaveSessionEventStore reopened = new StarweaveSessionEventStore(64, path);
                JSONArray history = reopened.historyPage(groupId, sessionId, null, 20)
                        .getJSONArray("events");
                List<JSONObject> inputs = new ArrayList<>();
                for (int i = 0; i < history.size(); i++) {
                    JSONObject event = history.getJSONObject(i);
                    if ("USER_MESSAGE_ACCEPTED".equals(event.getString("type"))) inputs.add(event);
                }
                assertEquals(1, inputs.size());
                assertEquals(prompt, inputs.get(0).getJSONObject("payload").getString("content"));
            }
        } finally {
            registry.closeAllForShutdown();
        }
    }

    @Test public void rawDownloadPreservesBytesAndAuthenticationThroughCenterProxy() throws Exception {
        AcpClientRegistry registry = registry(new FakeFactory());
        StarweaveSessionManager manager = manager(registry);
        com.mola.cmd.proxy.app.acp.configui.ConfigUiServer server = new com.mola.cmd.proxy.app.acp.configui.ConfigUiServer(0, () -> {}, ignored -> {});
        com.sun.net.httpserver.HttpServer center = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        com.mola.cmd.proxy.app.acp.configui.EnvironmentHttpProxy proxy = new com.mola.cmd.proxy.app.acp.configui.EnvironmentHttpProxy();
        okhttp3.OkHttpClient browser = new okhttp3.OkHttpClient();
        StarweaveSessionApiBridge.install(manager);
        try {
            JSONObject opened = manager.open("Robot");
            Path file = temporary.getRoot().toPath().resolve("测试.jar");
            byte[] bytes = new byte[] {80, 75, 0, (byte)255, 13, 10}; Files.write(file, bytes);
            server.start();
            java.lang.reflect.Method bound = server.getClass().getDeclaredMethod("getBoundPort");bound.setAccessible(true);
            final int targetPort = (Integer) bound.invoke(server);
            java.lang.reflect.Field field = server.getClass().getDeclaredField("registryManager");field.setAccessible(true);
            Object runtimeRegistry = field.get(server);
            java.lang.reflect.Field configField = runtimeRegistry.getClass().getDeclaredField("config");configField.setAccessible(true);
            com.mola.cmd.proxy.app.acp.registry.model.RegistryConfig config = new com.mola.cmd.proxy.app.acp.registry.model.RegistryConfig();
            com.mola.cmd.proxy.app.acp.registry.RegistryEnvironmentAccess.setPassword(config, "test-only");configField.set(runtimeRegistry, config);
            String cookie = com.mola.cmd.proxy.app.acp.registry.RegistryEnvironmentAccess.cookieName(config) + "="
                    + com.mola.cmd.proxy.app.acp.registry.RegistryEnvironmentAccess.ticket(config, System.currentTimeMillis());
            center.createContext("/", exchange -> proxy.forward(exchange, targetPort));center.start();
            JSONObject input = JSONObject.parseObject(opened.toJSONString());input.put("target", file.toString()); input.put("requestId", "raw-http");
            for (int port : new int[] {targetPort, center.getAddress().getPort()}) {
                String url = "http://127.0.0.1:" + port + "/api/starweave/v1/sessions/file-download?instance=remote-target";
                // The direct request must use this test instance, while the center forwards the remote selector.
                if (port == targetPort) url = "http://127.0.0.1:" + port + "/api/starweave/v1/sessions/file-download";
                okhttp3.Request request = new okhttp3.Request.Builder().url(url).post(okhttp3.RequestBody.create(okhttp3.MediaType.parse("application/json"), input.toJSONString())).build();
                try (okhttp3.Response response = browser.newCall(request).execute()) { assertEquals(401, response.code()); }
                try (okhttp3.Response response = browser.newCall(request.newBuilder().header("Cookie", cookie).build()).execute()) {
                    assertEquals(200, response.code());assertArrayEquals(bytes, response.body().bytes());
                    assertTrue(response.header("Content-Disposition").contains("%E6%B5%8B%E8%AF%95.jar"));
                }
                input.put("generation", opened.getLongValue("generation") + 1);
                okhttp3.Request stale = request.newBuilder().header("Cookie", cookie).post(okhttp3.RequestBody.create(okhttp3.MediaType.parse("application/json"), input.toJSONString())).build();
                try (okhttp3.Response response = browser.newCall(stale).execute()) { assertNotEquals(200, response.code()); }
                input.put("generation", opened.getLongValue("generation"));
                // PNG above both old preview limits must survive the HTTP envelope and proxy unchanged.
                byte[] png = new byte[2 * 1024 * 1024 + 128];
                java.io.ByteArrayOutputStream encoded = new java.io.ByteArrayOutputStream();
                javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(1, 1,
                        java.awt.image.BufferedImage.TYPE_INT_ARGB), "png", encoded);
                byte[] validPng = encoded.toByteArray();
                System.arraycopy(validPng, 0, png, 0, validPng.length);
                Path image = temporary.getRoot().toPath().resolve("image.png");Files.write(image,png);
                JSONObject imageInput = JSONObject.parseObject(input.toJSONString());imageInput.put("target",image.toString());
                okhttp3.Request imageRequest = request.newBuilder().url(url.replace("file-download","file-preview")).header("Cookie",cookie)
                        .post(okhttp3.RequestBody.create(okhttp3.MediaType.parse("application/json"),imageInput.toJSONString())).build();
                try (okhttp3.Response response = browser.newCall(imageRequest).execute()) {
                    assertEquals(200,response.code());JSONObject data=JSONObject.parseObject(response.body().string()).getJSONObject("data");
                    assertEquals("image/png",data.getString("mediaType"));assertFalse(data.getBooleanValue("truncated"));
                    assertArrayEquals(png,Base64.getDecoder().decode(data.getString("contentBase64")));
                }
                registry.getClient(opened.getString("groupId")).getHistoryManager().saveFiles(opened.getString("sessionId"),
                        java.util.Collections.singletonList(java.util.Collections.singletonMap("attachment.png",Base64.getEncoder().encodeToString(png))));
                JSONArray resources=manager.resources(opened.getString("groupId"),opened.getString("sessionId"),opened.getLongValue("generation"));
                JSONObject preview=manager.previewResource(opened.getString("groupId"),opened.getString("sessionId"),opened.getLongValue("generation"),resources.getJSONObject(0).getString("resourceId"));
                assertFalse(preview.getBooleanValue("truncated"));assertEquals("image",preview.getString("kind"));
                assertArrayEquals(png,Base64.getDecoder().decode(preview.getString("contentBase64")));
            }
        } finally {
            StarweaveSessionApiBridge.clear(manager);proxy.close();center.stop(0);server.stop();registry.closeAllForShutdown();
            browser.connectionPool().evictAll();browser.dispatcher().executorService().shutdownNow();
        }
    }

    @Test
    public void errorClientCanCreateNewSessionAndFailedCreationPreservesOld() throws Exception {
        FakeFactory factory = new FakeFactory();
        AcpClientRegistry registry = registry(factory);
        try {
            StarweaveSessionManager manager = manager(registry);
            JSONObject opened = manager.open("Robot");
            String group = opened.getString("groupId");
            FakeClient original = (FakeClient) registry.getClient(group);
            original.markError();
            factory.failNextStart = true;
            try {
                manager.newSession(group, opened.getString("sessionId"), opened.getLongValue("generation"));
                fail("planned failure");
            } catch (IOException expected) { }
            assertSame(original, registry.getClient(group));
            assertFalse(original.closed);
            assertEquals("ERROR", manager.status(group).getString("state"));
            JSONObject next = manager.newSession(group, opened.getString("sessionId"),
                    opened.getLongValue("generation"));
            assertNotEquals(opened.getString("sessionId"), next.getString("sessionId"));
            assertEquals(opened.getLongValue("generation") + 1, next.getLongValue("generation"));
            assertTrue(original.closed);
            assertEquals(0, original.wakeRotations);
        } finally { registry.closeAllForShutdown(); }
    }

    @Test
    public void manualNewSessionReplacesExpiredSleepingClientWithoutWaking() throws Exception {
        FakeFactory factory = new FakeFactory();
        AcpClientRegistry registry = registry(factory);
        try {
            StarweaveSessionManager manager = manager(registry);
            JSONObject opened = manager.open("Robot");
            String groupId = opened.getString("groupId");
            FakeClient old = (FakeClient) registry.getClient(groupId);
            old.sleepWithExpiredSession();
            JSONObject replaced = manager.newSession(groupId,
                    opened.getString("sessionId"), opened.getLongValue("generation"));
            assertEquals(0, old.wakeRotations);
            assertTrue(old.closed);
            assertNotEquals(opened.getString("sessionId"), replaced.getString("sessionId"));
            assertEquals(opened.getLongValue("generation") + 1, replaced.getLongValue("generation"));
            JSONObject batch = manager.eventBatch(groupId, replaced.getString("sessionId"), 0L, null);
            int rotations = 0;
            for (Object value : batch.getJSONArray("events")) {
                JSONObject event = (JSONObject) value;
                assertNotEquals("LIFECYCLE_EVENT", event.getString("type"));
                if ("SESSION_REPLACED".equals(event.getString("type"))) {
                    rotations++;
                    assertEquals("MANUAL", event.getJSONObject("payload").getString("reason"));
                }
            }
            assertEquals(1, rotations);
        } finally {
            registry.closeAllForShutdown();
        }
    }

    @Test
    public void lifecyclePreservesGenerationAndDeleteForcesNewOpen() throws Exception {
        FakeFactory factory = new FakeFactory();
        AcpClientRegistry registry = registry(factory);
        StarweaveSessionManager manager = manager(registry);

        JSONObject opened = manager.open("Robot");
        String groupId = opened.getString("groupId");
        String firstSession = opened.getString("sessionId");
        long firstGeneration = opened.getLongValue("generation");
        assertEquals("STARWEAVE",
                opened.getJSONObject("address").getString("surface"));

        JSONObject replaced = manager.newSession(
                groupId, firstSession, firstGeneration);
        assertNotEquals(firstSession, replaced.getString("sessionId"));
        assertEquals(firstGeneration + 1L, replaced.getLongValue("generation"));

        JSONObject restored = manager.restore(groupId, "provider-history-session",
                replaced.getString("sessionId"), replaced.getLongValue("generation"));
        assertEquals("provider-history-session", restored.getString("sessionId"));
        assertEquals(replaced.getLongValue("generation") + 1L,
                restored.getLongValue("generation"));

        JSONObject deleted = manager.delete(groupId, restored.getString("sessionId"),
                restored.getLongValue("generation"));
        assertFalse(deleted.getBooleanValue("active"));
        assertTrue(deleted.getBooleanValue("forceNewOnNextOpen"));
        assertNull(registry.getClient(groupId));
        assertTrue(manager.list().isEmpty());

        JSONObject reopened = manager.open("Robot");
        assertNotEquals("provider-history-session", reopened.getString("sessionId"));
        assertTrue(factory.lastCreated.forceNew);
        assertTrue(reopened.getLongValue("generation") > deleted.getLongValue("generation"));
        assertEquals(1, manager.list().size());
        registry.closeAllForShutdown();
    }

    @Test
    public void robotRefreshReopensPreviouslyActiveStarweaveSession() throws Exception {
        FakeFactory factory = new FakeFactory();
        AcpClientRegistry registry = registry(factory);
        StarweaveSessionManager manager = manager(registry);
        JSONObject opened = manager.open("Robot");
        String groupId = opened.getString("groupId");

        registry.closeByGroupId(groupId);
        assertNull(registry.getClient(groupId));

        JSONObject reopened = manager.reopenAfterRobotRefresh("Robot", "Robot");

        assertNotNull(reopened);
        assertTrue(reopened.getBooleanValue("active"));
        assertNotNull(registry.getClient(groupId));
        assertTrue(reopened.getLongValue("generation")
                > opened.getLongValue("generation"));
        registry.closeAllForShutdown();
    }

    @Test
    public void talkToAutoOpensMissingTargetAndMakesItVisibleInSessionList()
            throws Exception {
        AcpRobotParam robotA = robot("A");
        AcpRobotParam robotB = robot("B");
        Map<String, AcpRobotParam> robots = new LinkedHashMap<>();
        robots.put("A", robotA);
        robots.put("B", robotB);
        Map<String, String> routes = new java.util.concurrent.ConcurrentHashMap<>();
        FakeFactory factory = new FakeFactory();
        AcpClientRegistry registry = registry(factory);
        TalkToDispatcher dispatcher = new TalkToDispatcher(robots, registry, routes);
        StarweaveSessionManager manager = new StarweaveSessionManager(
                "instance-test", registry, robots::get,
                (groupId, client, robot) -> routes.put(
                        "STARWEAVE:starweave-instance-test:" + robot.getName(), groupId),
                new StarweaveSessionIndex(temporary.newFolder("talkto-index")
                        .toPath().resolve("sessions.json")),
                new StarweaveSessionEventStore(64));
        dispatcher.setStarweaveSessionStarter(manager::open);
        JSONObject openedA = manager.open("A");

        String result = dispatcher.deliver(new TalkToRequest("B", "请检查", 0),
                "A", "starweave-instance-test", openedA.getString("groupId"),
                robotA.getContacts());

        assertTrue(result, result.contains("已成功将消息发送给 B"));
        String groupB = StarweaveIdentity.identity(
                "instance-test", "B").getLogicalId();
        FakeClient clientB = (FakeClient) registry.getClient(groupB);
        assertNotNull(clientB);
        assertTrue(clientB.sentMessage.contains("请检查"));
        assertEquals(2, manager.list().size());
        assertTrue(manager.status(groupB).getBooleanValue("active"));
        registry.closeAllForShutdown();
    }

    @Test
    public void talkToReportsFailureWhenAutomaticOpenFailsAndCanRetry() throws Exception {
        AcpRobotParam robotA = robot("A");
        AcpRobotParam robotB = robot("B");
        Map<String, AcpRobotParam> robots = new LinkedHashMap<>();
        robots.put("A", robotA);
        robots.put("B", robotB);
        Map<String, String> routes = new java.util.concurrent.ConcurrentHashMap<>();
        FakeFactory factory = new FakeFactory();
        AcpClientRegistry registry = registry(factory);
        TalkToDispatcher dispatcher = new TalkToDispatcher(robots, registry, routes);
        StarweaveSessionManager manager = new StarweaveSessionManager(
                "instance-test", registry, robots::get,
                (groupId, client, robot) -> routes.put(
                        "STARWEAVE:starweave-instance-test:" + robot.getName(), groupId),
                new StarweaveSessionIndex(temporary.newFolder("talkto-failure-index")
                        .toPath().resolve("sessions.json")),
                new StarweaveSessionEventStore(64));
        dispatcher.setStarweaveSessionStarter(manager::open);
        JSONObject openedA = manager.open("A");
        factory.failNextStart = true;

        String failed = dispatcher.deliver(new TalkToRequest("B", "请检查", 0),
                "A", "starweave-instance-test", openedA.getString("groupId"),
                robotA.getContacts());

        assertTrue(failed, failed.contains("发送失败"));
        assertEquals(1, manager.list().size());

        String retried = dispatcher.deliver(new TalkToRequest("B", "请检查", 0),
                "A", "starweave-instance-test", openedA.getString("groupId"),
                robotA.getContacts());
        assertTrue(retried, retried.contains("已成功将消息发送给 B"));
        assertEquals(2, manager.list().size());
        registry.closeAllForShutdown();
    }

    @Test
    public void concurrentOpenCreatesOnlyOneVisibleSession() throws Exception {
        FakeFactory factory = new FakeFactory();
        factory.startDelayMillis = 50L;
        AcpClientRegistry registry = registry(factory);
        StarweaveSessionManager manager = manager(registry);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            java.util.concurrent.Callable<JSONObject> open = () -> {
                ready.countDown();
                start.await();
                return manager.open("Robot");
            };
            Future<JSONObject> first = executor.submit(open);
            Future<JSONObject> second = executor.submit(open);
            ready.await();
            start.countDown();

            assertEquals(first.get().getString("sessionId"),
                    second.get().getString("sessionId"));
            assertEquals(1, factory.sequence.get());
            assertEquals(1, manager.list().size());
        } finally {
            executor.shutdownNow();
            registry.closeAllForShutdown();
        }
    }

    @Test
    public void failedNewSessionLeavesManagerAndRegistryOnPreviousGeneration()
            throws Exception {
        FakeFactory factory = new FakeFactory();
        AcpClientRegistry registry = registry(factory);
        StarweaveSessionManager manager = manager(registry);
        JSONObject opened = manager.open("Robot");
        AcpClient original = registry.getClient(opened.getString("groupId"));
        factory.failNextStart = true;

        try {
            manager.newSession(opened.getString("groupId"),
                    opened.getString("sessionId"), opened.getLongValue("generation"));
            fail("new session should fail");
        } catch (IOException expected) {
            assertEquals("planned start failure", expected.getMessage());
        }

        JSONObject current = manager.status(opened.getString("groupId"));
        assertSame(original, registry.getClient(opened.getString("groupId")));
        assertEquals(opened.getString("sessionId"), current.getString("sessionId"));
        assertEquals(opened.getLongValue("generation"), current.getLongValue("generation"));
        assertFalse(((FakeClient) original).closed);
        registry.closeAllForShutdown();
    }

    @Test
    public void sharedLifecycleReplacementReinstallsProjectionAndPublishesLocally()
            throws Exception {
        FakeFactory factory = new FakeFactory();
        AcpClientRegistry registry = registry(factory);
        StarweaveSessionManager manager = manager(registry);
        JSONObject opened = manager.open("Robot");
        String groupId = opened.getString("groupId");
        AcpClient original = registry.getClient(groupId);
        MainSessionApplicationService service =
                new MainSessionApplicationService(registry);

        AcpClient replacement = service.replaceIfCurrent(groupId, original, null,
                client -> manager.initializeReplacement(
                        groupId, client, client.getRobotParam()));
        manager.onSessionReplaced(groupId, original.getSessionId(),
                replacement.getSessionId(), "SCHEDULE");

        JSONObject current = manager.status(groupId);
        assertEquals(replacement.getSessionId(), current.getString("sessionId"));
        assertEquals(opened.getLongValue("generation") + 1L,
                current.getLongValue("generation"));
        JSONObject batch = manager.eventBatch(groupId, replacement.getSessionId(),
                0L, current.getLong("generation"));
        assertEquals("SESSION_REPLACED", batch.getJSONArray("events")
                .getJSONObject(0).getString("type"));
        assertEquals("SCHEDULE", batch.getJSONArray("events")
                .getJSONObject(0).getJSONObject("payload").getString("reason"));
        registry.closeAllForShutdown();
    }

    @Test
    public void sleepingClientWakeRotationSyncsIndexAndFilesUserMessageOnNewSession()
            throws Exception {
        FakeFactory factory = new FakeFactory();
        AcpClientRegistry registry = registry(factory);
        StarweaveSessionManager manager = manager(registry);
        JSONObject opened = manager.open("Robot");
        String groupId = opened.getString("groupId");
        String oldSession = opened.getString("sessionId");
        long oldGeneration = opened.getLongValue("generation");
        FakeClient client = (FakeClient) registry.getClient(groupId);
        client.sleepWithExpiredSession();

        JSONObject sent = manager.send(groupId, "after wake", oldSession,
                oldGeneration, "REJECT");

        assertTrue(sent.getBooleanValue("accepted"));
        JSONObject status = manager.status(groupId);
        String newSession = status.getString("sessionId");
        assertNotEquals(oldSession, newSession);
        assertEquals(oldGeneration + 1L, status.getLongValue("generation"));

        JSONObject batch = manager.eventBatch(groupId, newSession, 0L, null);
        boolean replaced = false;
        boolean userOnNewSession = false;
        for (int i = 0; i < batch.getJSONArray("events").size(); i++) {
            JSONObject event = batch.getJSONArray("events").getJSONObject(i);
            if ("SESSION_REPLACED".equals(event.getString("type"))) {
                replaced = true;
                assertEquals("AUTO_IDLE",
                        event.getJSONObject("payload").getString("reason"));
                assertEquals(oldSession,
                        event.getJSONObject("payload").getString("oldSessionId"));
            }
            if ("USER_MESSAGE_ACCEPTED".equals(event.getString("type"))) {
                userOnNewSession = true;
                assertEquals(oldGeneration + 1L, event.getLongValue("generation"));
            }
        }
        assertTrue("SESSION_REPLACED must be published on the new session", replaced);
        assertTrue("user message must be filed on the new session", userOnNewSession);
        registry.closeAllForShutdown();
    }

    @Test
    public void wakeFallbackWithAutoRotationDisabledSyncsIndexAndAcceptsNextMessage()
            throws Exception {
        AcpClientRegistry registry = registry(new FakeFactory());
        try {
            StarweaveSessionManager manager = manager(registry);
            JSONObject opened = manager.open("Robot");
            String groupId = opened.getString("groupId");
            String oldSession = opened.getString("sessionId");
            long oldGeneration = opened.getLongValue("generation");
            FakeClient client = (FakeClient) registry.getClient(groupId);
            com.mola.cmd.proxy.app.acp.AutoNewSessionConfig config =
                    new com.mola.cmd.proxy.app.acp.AutoNewSessionConfig();
            config.setEnabled(false);
            client.getRobotParam().setAutoNewSession(config);
            assertTrue(client.restoreSleepAfterRestart());

            assertTrue(manager.send(groupId, "wake fallback", oldSession,
                    oldGeneration, "REJECT").getBooleanValue("accepted"));
            JSONObject current = manager.status(groupId);
            String newSession = current.getString("sessionId");
            assertNotEquals(oldSession, newSession);
            assertEquals(oldGeneration + 1L, current.getLongValue("generation"));

            JSONArray events = manager.eventBatch(groupId, newSession, 0L, null)
                    .getJSONArray("events");
            boolean replaced = false;
            boolean messageOnNewSession = false;
            for (int i = 0; i < events.size(); i++) {
                JSONObject event = events.getJSONObject(i);
                assertEquals(newSession, event.getString("sessionId"));
                assertEquals(oldGeneration + 1L, event.getLongValue("generation"));
                if ("SESSION_REPLACED".equals(event.getString("type"))) {
                    replaced = true;
                    assertEquals(oldSession,
                            event.getJSONObject("payload").getString("oldSessionId"));
                }
                if ("USER_MESSAGE_ACCEPTED".equals(event.getString("type"))) {
                    messageOnNewSession = true;
                }
            }
            assertTrue(replaced);
            assertTrue(messageOnNewSession);
            client.completePrompt();
            assertTrue(manager.send(groupId, "next message", newSession,
                    current.getLongValue("generation"), "REJECT")
                    .getBooleanValue("accepted"));
        } finally {
            registry.closeAllForShutdown();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void agentToolRotationUpdatesIndexAndStartsPromptOnNewSession() throws Exception {
        AcpClientRegistry registry = registry(new FakeFactory());
        StarweaveSessionManager manager = manager(registry);
        JSONObject opened = manager.open("Robot");
        String groupId = opened.getString("groupId");
        FakeClient client = (FakeClient) registry.getClient(groupId);
        manager.send(groupId, "initial", opened.getString("sessionId"),
                opened.getLongValue("generation"), "REJECT");
        for (String fieldName : java.util.Arrays.asList("activeMcpOptions", "activeMcpListener")) {
            java.lang.reflect.Field field = AcpClient.class.getDeclaredField(fieldName);
            field.setAccessible(true);
            ((java.util.concurrent.atomic.AtomicReference<Object>) field.get(client))
                    .set("activeMcpOptions".equals(fieldName)
                            ? PromptOptions.defaults() : client.getLiveOutputListener());
        }
        com.google.gson.JsonObject args = new com.google.gson.JsonObject();
        args.addProperty("prompt", "continue on new session");
        com.mola.cmd.proxy.app.acp.action.ActionRuntimeRegistry.getInstance()
                .execute(client.getAuthSessionId(), "new_session", args);
        java.lang.reflect.Method finish = AcpClient.class.getDeclaredMethod(
                "finishSuccessfulTurn", long.class, PromptOptions.class);
        finish.setAccessible(true);
        finish.invoke(client, client.getLifecycleGeneration(), PromptOptions.defaults());
        JSONObject status = manager.status(groupId);
        assertNotEquals(opened.getString("sessionId"), status.getString("sessionId"));
        assertEquals(opened.getLongValue("generation") + 1, status.getLongValue("generation"));
        assertEquals("continue on new session", client.sentMessage);
        com.alibaba.fastjson.JSONArray events = manager.eventBatch(groupId,
                status.getString("sessionId"), 0L, null).getJSONArray("events");
        assertEquals("SESSION_REPLACED", events.getJSONObject(0).getString("type"));
        assertEquals("AGENT_TOOL", events.getJSONObject(0).getJSONObject("payload").getString("reason"));
        assertEquals("USER_MESSAGE_ACCEPTED", events.getJSONObject(1).getString("type"));
        assertEquals("continue on new session",
                events.getJSONObject(1).getJSONObject("payload").getString("content"));
        assertNotNull(events.getJSONObject(1).getJSONObject("payload").getString("messageId"));
        registry.closeAllForShutdown();
    }

    @Test
    public void externalChannelInboundUsesDedicatedCardEventInsteadOfUserMessage()
            throws Exception {
        FakeFactory factory = new FakeFactory();
        AcpClientRegistry registry = registry(factory);
        StarweaveSessionManager manager = manager(registry);
        JSONObject opened = manager.open("Robot");
        JSONObject metadata = new JSONObject(true);
        metadata.put("senderDisplayName", "小王");

        manager.publishInbound(opened.getString("groupId"),
                opened.getString("sessionId"), "请确认报价", "CHANNEL", metadata);

        JSONObject batch = manager.eventBatch(opened.getString("groupId"),
                opened.getString("sessionId"), 0L, opened.getLong("generation"));
        JSONObject event = null;
        for (int i = 0; i < batch.getJSONArray("events").size(); i++) {
            JSONObject candidate = batch.getJSONArray("events").getJSONObject(i);
            if ("CHANNEL_MESSAGE_RECEIVED".equals(candidate.getString("type"))) {
                event = candidate;
                break;
            }
        }
        assertNotNull(event);
        assertEquals("CHANNEL_MESSAGE_RECEIVED", event.getString("type"));
        assertEquals("CHANNEL", event.getJSONObject("payload").getString("source"));
        assertEquals("请确认报价", event.getJSONObject("payload").getString("content"));
        registry.closeAllForShutdown();
    }

    @Test
    public void sameNamedStagedUploadsAreBothDeliveredToAcpSend()
            throws Exception {
        FakeFactory factory = new FakeFactory();
        AcpClientRegistry registry = registry(factory);
        StarweaveSessionIndex index = new StarweaveSessionIndex(
                temporary.newFolder("upload-index").toPath().resolve("sessions.json"));
        StarweaveUploadStore uploadStore = new StarweaveUploadStore(
                temporary.newFolder("uploads").toPath());
        AcpRobotParam robot = new AcpRobotParam();
        robot.setName("Robot");
        robot.setWorkDir(temporary.getRoot().getAbsolutePath());
        StarweaveSessionManager manager = new StarweaveSessionManager(
                "instance-test", registry, name -> robot,
                (groupId, client, configuredRobot) -> { }, index,
                new StarweaveSessionEventStore(64), uploadStore);

        JSONObject opened = manager.open("Robot");
        byte[] firstContent = "first attachment reaches ACP".getBytes(StandardCharsets.UTF_8);
        byte[] secondContent = "second attachment reaches ACP".getBytes(StandardCharsets.UTF_8);
        JSONObject firstUpload = manager.upload(opened.getString("groupId"),
                opened.getString("sessionId"), opened.getLongValue("generation"),
                "proof.txt", Base64.getEncoder().encodeToString(firstContent));
        JSONObject secondUpload = manager.upload(opened.getString("groupId"),
                opened.getString("sessionId"), opened.getLongValue("generation"),
                "proof.txt", Base64.getEncoder().encodeToString(secondContent));

        JSONObject sent = manager.send(opened.getString("groupId"), "inspect attachment",
                opened.getString("sessionId"), opened.getLongValue("generation"),
                "REJECT", java.util.Arrays.asList(
                        firstUpload.getString("uploadId"), secondUpload.getString("uploadId")));

        assertTrue(sent.getBooleanValue("accepted"));
        assertEquals("inspect attachment", factory.lastCreated.sentMessage);
        assertNotNull(factory.lastCreated.sentFiles);
        assertEquals(2, factory.lastCreated.sentFiles.size());
        assertArrayEquals(firstContent, Base64.getDecoder().decode(
                factory.lastCreated.sentFiles.get(0).get("proof.txt")));
        assertArrayEquals(secondContent, Base64.getDecoder().decode(
                factory.lastCreated.sentFiles.get(1).get("proof.txt")));
        registry.closeAllForShutdown();
    }

    @Test
    public void fileLinkPreviewUsesCurrentSessionWorkspaceAndRejectsStaleGeneration()
            throws Exception {
        Path workspace = temporary.newFolder("preview-workspace").toPath();
        Files.write(workspace.resolve("README.md"),
                "# Starweave preview\n".getBytes(StandardCharsets.UTF_8));
        AcpRobotParam robot = new AcpRobotParam();
        robot.setName("Robot");
        robot.setWorkDir(workspace.toString());
        FakeFactory factory = new FakeFactory();
        AcpClientRegistry registry = registry(factory);
        StarweaveSessionManager manager = new StarweaveSessionManager(
                "instance-test", registry, name -> robot,
                (groupId, client, configuredRobot) -> { },
                new StarweaveSessionIndex(temporary.newFolder("preview-index")
                        .toPath().resolve("sessions.json")),
                new StarweaveSessionEventStore(64));
        JSONObject opened = manager.open("Robot");

        com.mola.cmd.proxy.app.acp.filepreview.TextFilePreviewResult preview =
                manager.previewTextFile("preview-request", opened.getString("groupId"),
                        opened.getString("sessionId"), opened.getLongValue("generation"),
                        "README.md", 1024, null);

        assertTrue(preview.isAccepted());
        assertEquals("# Starweave preview\n", preview.getData().get("content"));
        try {
            manager.previewTextFile("stale-request", opened.getString("groupId"),
                    opened.getString("sessionId"), opened.getLongValue("generation") + 1L,
                    "README.md", 1024, null);
            fail("stale generation must not read a file");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().startsWith("SESSION_STALE"));
        }
        registry.closeAllForShutdown();
    }

    @Test
    public void restartRecoversEveryActiveClosedSessionAndSkipsDeletedSlots()
            throws Exception {
        StarweaveSessionIndex index = new StarweaveSessionIndex(
                temporary.newFolder("recovery-index").toPath().resolve("sessions.json"));
        String robotGroup = StarweaveIdentity.identity(
                "instance-test", "Robot").getLogicalId();
        String secondGroup = StarweaveIdentity.identity(
                "instance-test", "Second").getLogicalId();
        String deletedGroup = StarweaveIdentity.identity(
                "instance-test", "Deleted").getLogicalId();
        index.activate("Robot", robotGroup, "persisted-robot-session");
        index.activate("Second", secondGroup, "persisted-second-session");
        index.activate("Deleted", deletedGroup, "deleted-session");
        index.markDeleted(deletedGroup);

        FakeFactory factory = new FakeFactory();
        AcpClientRegistry registry = registry(factory);
        StarweaveSessionManager manager = new StarweaveSessionManager(
                "instance-test", registry, name -> {
                    AcpRobotParam robot = new AcpRobotParam();
                    robot.setName(name);
                    robot.setWorkDir(temporary.getRoot().getAbsolutePath());
                    return robot;
                }, (groupId, client, robot) -> { }, index,
                new StarweaveSessionEventStore(64));

        JSONObject recovery = manager.recoverActiveSessions(robotGroup::equals);

        assertEquals(2, recovery.getIntValue("attempted"));
        assertEquals(2, recovery.getIntValue("recoveredCount"));
        assertEquals(0, recovery.getIntValue("failedCount"));
        assertNotNull(registry.getClient(robotGroup));
        assertNotNull(registry.getClient(secondGroup));
        assertNull(registry.getClient(deletedGroup));
        assertEquals(AcpClient.State.SLEEP, registry.getClient(robotGroup).getState());
        assertEquals(AcpClient.State.READY, registry.getClient(secondGroup).getState());
        assertEquals(2, factory.sequence.get());
        registry.closeAllForShutdown();
    }

    @Test public void activeReplicasDiscoverAndSendToTheirSourceAgentsProactiveTargets() throws Exception {
        AcpClientRegistry registry = registry(new FakeFactory());
        AcpRobotParam robot = robot("Robot"), other = robot("Other");
        String instance = "instance-test";
        String primary = StarweaveIdentity.groupId(instance, robot.getName());
        StarweaveSessionManager manager = new StarweaveSessionManager(instance, registry,
                name -> robot.getName().equals(name) ? robot : other.getName().equals(name) ? other : null,
                (group, client, configured) -> { },
                new StarweaveSessionIndex(temporary.newFolder().toPath().resolve("sessions.json")),
                new StarweaveSessionEventStore(64), new StarweaveUploadStore(),
                () -> Arrays.asList(robot, other));

        ChannelBinding binding = new ChannelBinding();
        binding.setType(ChannelBinding.TYPE_MAIN);
        binding.setInstanceId(instance);
        binding.setGroupId(primary);
        ChannelConfig config = new ChannelConfig();
        config.setId("wecom");
        config.setType(ChannelConfig.TYPE_WECOM_WS);
        config.setEnabled(true);
        config.setBotId("test-bot");
        config.setSecret("test-secret");
        config.setBinding(binding);
        config.setOutboundTargets(Collections.singletonList(
                new ChannelOutboundTarget("alerts", "configured-chat", "测试通知")));
        List<String> delivered = new ArrayList<>();
        ChannelAdapter adapter = new ChannelAdapter() {
            @Override public String getChannelId() { return config.getId(); }
            @Override public ChannelStatus getStatus() { return ChannelStatus.CONNECTED; }
            @Override public void start() { }
            @Override public void stop() { }
            @Override public ChannelSendResult send(ChannelReplyRoute route, String text) {
                throw new AssertionError("Expected a configured proactive target");
            }
            @Override public ChannelSendResult sendProactive(String chatId, String text) {
                delivered.add(chatId);
                return ChannelSendResult.success("proactive");
            }
        };
        TalkToDispatcher dispatcher = new TalkToDispatcher(Collections.emptyMap(), registry, Collections.emptyMap());
        StarweaveSessionApiBridge.install(manager);
        try (ChannelManager channels = new ChannelManager(Collections.singletonList(config),
                instance, registry, dispatcher, (configured, bridge) -> adapter)) {
            JSONObject manual = manager.createReplica(robot.getName(), "manual");
            String channelReplica = manager.openChannelReplica(primary, "wecom", "group",
                    "inbound-chat", "Original chat").getString("groupId");
            String outsider = manager.createReplica(other.getName(), "outsider").getString("groupId");
            assertNull(registry.getClient(primary));
            channels.start();

            TalkToRequest request = new TalkToRequest("channel:alerts", "Result", 0);
            String owner = StarweaveIdentity.ownerId(instance);
            for (String group : Arrays.asList(primary, manual.getString("groupId"), channelReplica)) {
                TalkToContextInjector injector = new TalkToContextInjector(dispatcher, group);
                assertTrue(injector.buildContext(Collections.emptyList(), Collections.emptyMap(), "Robot")
                        .contains("target: channel:alerts"));
                String result = dispatcher.deliver(request, "Robot", owner, group, Collections.emptyList());
                assertTrue(result, result.contains("已通过外部信道主动发送"));
            }
            assertEquals(Arrays.asList("configured-chat", "configured-chat", "configured-chat"), delivered);

            String deleted = manual.getString("groupId");
            manager.delete(deleted, manual.getString("sessionId"), manual.getLongValue("generation"));
            for (String group : Arrays.asList(outsider, deleted)) {
                assertFalse(dispatcher.hasEnabledChannelForGroup(group));
                assertTrue(dispatcher.contactsForGroup(group).isEmpty());
                String result = dispatcher.deliver(request, "Robot", owner, group, Collections.emptyList());
                assertTrue(result, result.contains("当前 ACP 不是该信道绑定的 client"));
            }
            assertEquals(3, delivered.size());
        } finally {
            StarweaveSessionApiBridge.clear(manager);
            registry.closeAllForShutdown();
        }
    }

    @Test public void replicasShareConfigurationAndKeepSeparateHistoryAcrossRestart() throws Exception {
        AcpClientRegistry firstRegistry = registry(new FakeFactory());
        Path path = temporary.newFolder("replicas").toPath().resolve("sessions.json");
        AcpRobotParam source = robot("Robot");
        source.setModel("shared-model");
        StarweaveSessionManager first = new StarweaveSessionManager("instance-test", firstRegistry,
                name -> "Robot".equals(name) ? source : null, (group, client, config) -> {},
                new StarweaveSessionIndex(path), new StarweaveSessionEventStore(64));
        JSONObject primary = first.open("Robot");
        JSONObject manual = first.createReplica("Robot", "replica-request");
        String manualGroup = manual.getString("groupId");
        assertEquals(1, manual.getIntValue("replicaNumber"));
        assertEquals("manual", manual.getString("source"));
        assertEquals("Robot", manual.getString("robotName"));
        assertEquals("Robot[1]", firstRegistry.getClient(manualGroup).getRobotParam().getName());
        assertEquals("shared-model", firstRegistry.getClient(manualGroup).getRobotParam().getModel());
        assertNotEquals(firstRegistry.getClient(primary.getString("groupId")).getQueryNamespaceKey(),
                firstRegistry.getClient(manualGroup).getQueryNamespaceKey());
        assertEquals(manualGroup, first.createReplica("Robot", "replica-request").getString("groupId"));
        assertTrue(first.send(manualGroup, "修复构建脚本", manual.getString("sessionId"),
                manual.getLongValue("generation"), "REJECT").getBooleanValue("accepted"));
        firstRegistry.closeAllForShutdown();

        AcpClientRegistry secondRegistry = registry(new FakeFactory());
        StarweaveSessionManager second = new StarweaveSessionManager("instance-test", secondRegistry,
                name -> "Robot".equals(name) ? source : null, (group, client, config) -> {},
                new StarweaveSessionIndex(path), new StarweaveSessionEventStore(64));
        try {
            assertEquals(2, second.recoverActiveSessions().getIntValue("recoveredCount"));
            assertEquals("修复构建脚本", second.status(manualGroup).getString("title"));
            assertEquals(manualGroup, second.open("Robot[1]").getString("groupId"));
            assertEquals(2, second.createReplica("Robot", "next").getIntValue("replicaNumber"));
        } finally {
            secondRegistry.closeAllForShutdown();
        }
    }

    @Test public void replicaNumberUsesLiveMaximumAndPreservesDeletedChatReservation() throws Exception {
        Path path = temporary.newFolder("replica-numbering").toPath().resolve("replicas.json");
        StarweaveReplicaStore store = new StarweaveReplicaStore(path);
        StarweaveReplicaStore.Replica first = store.allocate("Robot", null, "first", null, name -> false);
        StarweaveReplicaStore.Replica second = store.allocate("Robot", null, "second", null, name -> false);
        StarweaveReplicaStore.Replica chat = store.allocate("Robot", "wecom-chat", null, null, name -> false);
        store.delete(second);
        store.delete(chat);

        StarweaveReplicaStore restored = new StarweaveReplicaStore(path);
        StarweaveReplicaStore.Replica replacement = restored.allocate("Robot", null, "replacement", null, name -> false);
        assertEquals(first.number + 1, replacement.number);
        assertEquals(second.address, replacement.address);
        assertNotEquals(second.id, replacement.id);
        assertEquals(4, restored.allocate("Robot", null, "fourth", null, name -> false).number);
        StarweaveReplicaStore.Replica rebuiltChat = restored.allocate("Robot", "wecom-chat", null, null, name -> false);
        assertEquals(chat.address, rebuiltChat.address);
        assertNotEquals(chat.id, rebuiltChat.id);
    }

    @Test public void concurrentWeComMessagesShareReplicaAndDeletionKeepsOnlyItsNumber() throws Exception {
        AcpClientRegistry registry = registry(new FakeFactory());
        StarweaveSessionManager manager = manager(registry);
        String primary = manager.open("Robot").getString("groupId");
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch latch = new CountDownLatch(1);
            java.util.concurrent.Callable<JSONObject> open = () -> {
                latch.await();
                return manager.openChannelReplica(primary, "wecom", "group", "same-id", "研发群");
            };
            Future<JSONObject> first = threads.submit(open);
            Future<JSONObject> second = threads.submit(open);
            latch.countDown();
            JSONObject group = first.get();
            String removedGroup = group.getString("groupId");
            assertEquals(removedGroup, second.get().getString("groupId"));
            assertEquals("研发群", group.getString("title"));
            JSONObject single = manager.openChannelReplica(primary, "wecom", "single", "same-id", "张三");
            assertEquals(2, single.getIntValue("replicaNumber"));
            assertFalse(manager.ownsChannelReplica(removedGroup, primary, "wecom", "single", "same-id"));
            manager.delete(removedGroup, group.getString("sessionId"), group.getLongValue("generation"));
            assertFalse(manager.isActiveReplica(removedGroup));
            JSONObject replacement = open.call();
            assertEquals(1, replacement.getIntValue("replicaNumber"));
            assertNotEquals(removedGroup, replacement.getString("groupId"));
            assertNotEquals(group.getString("sessionId"), replacement.getString("sessionId"));
            assertEquals(replacement.getString("groupId"), manager.open("Robot[1]").getString("groupId"));
            assertEquals(3, manager.createReplica("Robot", "new-manual").getIntValue("replicaNumber"));
        } finally {
            threads.shutdownNow();
            registry.closeAllForShutdown();
        }
    }

    @Test public void replyAndTaskIdentitiesDoNotFollowAReusedWeComAddress() throws Exception {
        AcpClientRegistry registry = registry(new FakeFactory());
        AcpRobotParam robot = robot("Robot");
        AcpRobotParam other = robot("无会话智能体");
        AcpRobotParam disabled = robot("Disabled");
        disabled.setEnabled(false);
        AcpRobotParam teamOnly = robot("Team Only");
        teamOnly.setOnlyTeamMember(true);
        Map<String, AcpRobotParam> robots = new java.util.concurrent.ConcurrentHashMap<>();
        Map<String, AcpRobotParam> taskRobots = new java.util.concurrent.ConcurrentHashMap<>();
        Map<String, String> routes = new java.util.concurrent.ConcurrentHashMap<>();
        String owner = StarweaveIdentity.ownerId("instance-test");
        TalkToDispatcher dispatcher = new TalkToDispatcher(robots, registry, routes);
        StarweaveSessionManager manager = new StarweaveSessionManager("instance-test", registry,
                name -> "Robot".equals(name) ? robot : "无会话智能体".equals(name) ? other : null, (group, client, runtime) -> {
                    robots.put(runtime.getName(), runtime);
                    routes.put("STARWEAVE:" + owner + ":" + runtime.getName(), group);
                    taskRobots.put(group, runtime);
                }, new StarweaveSessionIndex(temporary.newFolder("routing").toPath().resolve("sessions.json")),
                new StarweaveSessionEventStore(64), new StarweaveUploadStore(),
                () -> java.util.Arrays.asList(robot, other, disabled, teamOnly));
        manager.onReplicaDeleted(taskRobots::remove);
        dispatcher.setStarweaveSessionStarter(manager::open);
        dispatcher.setStarweaveReplicaAddress(manager::hasReplicaAddress);
        try {
            String primary = StarweaveIdentity.groupId("instance-test", robot.getName());
            String otherPrimary = StarweaveIdentity.groupId("instance-test", other.getName());
            com.mola.cmd.proxy.app.acp.channel.DefaultChannelBindingResolver channel =
                    new com.mola.cmd.proxy.app.acp.channel.DefaultChannelBindingResolver(registry, dispatcher, null);
            com.mola.cmd.proxy.app.acp.channel.model.ChannelBinding binding =
                    new com.mola.cmd.proxy.app.acp.channel.model.ChannelBinding();
            binding.setType("MAIN");
            binding.setGroupId(primary);
            com.mola.cmd.proxy.app.acp.channel.model.ChannelEvent event =
                    new com.mola.cmd.proxy.app.acp.channel.model.ChannelEvent("wecom", "msg-1",
                            "user", "用户", "你好",
                            new com.mola.cmd.proxy.app.acp.channel.model.ChannelReplyRoute(
                                    "req", "msg-1", "user", "chat", "group", 0));
            StarweaveSessionApiBridge.install(manager);
            assertTrue(binding.isCreateConversationReplica());
            assertEquals(2, StarweaveSessionApiBridge.channelAgents().size());
            assertEquals(primary, StarweaveSessionApiBridge.channelAgents().getJSONObject(0).getString("groupId"));
            assertEquals(0, manager.list().size());
            String oldGroup = channel.resolve(binding, event).getSenderKey();
            assertNotEquals(primary, oldGroup);
            assertTrue(StarweaveSessionApiBridge.ownsChannelReplica(oldGroup, primary, "wecom", "group", "chat"));
            assertNull(registry.getClient(primary));
            assertEquals(1, manager.list().size());
            assertEquals(oldGroup, channel.resolve(binding, event).getSenderKey());
            binding.setCreateConversationReplica(false);
            binding.setGroupId(otherPrimary);
            assertNull(registry.getClient(otherPrimary));
            assertEquals(otherPrimary, channel.resolve(binding, event).getSenderKey());
            binding.setGroupId(primary);
            assertEquals(primary, channel.resolve(binding, event).getSenderKey());
            JSONObject defaultSession = manager.status(primary);
            manager.delete(primary, defaultSession.getString("sessionId"), defaultSession.getLongValue("generation"));
            binding.setCreateConversationReplica(true);
            assertEquals(oldGroup, channel.resolve(binding, event).getSenderKey());
            binding.setCreateConversationReplica(false);
            assertEquals(primary, channel.resolve(binding, event).getSenderKey());
            binding.setCreateConversationReplica(true);
            assertEquals(oldGroup, channel.resolve(binding, event).getSenderKey());

            com.mola.cmd.proxy.app.acp.task.dispatch.LocalTaskExecutionDirectory tasks =
                    new com.mola.cmd.proxy.app.acp.task.dispatch.LocalTaskExecutionDirectory(
                            "instance-test", owner, taskRobots, null, null);
            JSONObject target = new JSONObject();
            target.put("groupId", oldGroup);
            target.put("agentId", "acp-Robot[1]");
            assertEquals(oldGroup, tasks.resolveAgent(target).getString("groupId"));
            JSONObject old = manager.status(oldGroup);
            manager.delete(oldGroup, old.getString("sessionId"), old.getLongValue("generation"));
            String newGroup = channel.resolve(binding, event).getSenderKey();
            assertNotEquals(oldGroup, newGroup);
            assertNull(tasks.resolveAgent(target));
            try (com.mola.cmd.proxy.app.acp.task.service.TaskService taskService =
                         new com.mola.cmd.proxy.app.acp.task.service.TaskService(
                                 temporary.newFolder("old-task").toPath(), "instance-test");
                 com.mola.cmd.proxy.app.acp.task.dispatch.LocalTaskDeliveryAdapter adapter =
                         new com.mola.cmd.proxy.app.acp.task.dispatch.LocalTaskDeliveryAdapter(taskService,
                                 (recipient, card, prompt) -> { throw new AssertionError("deleted recipient"); },
                                 recipient -> !manager.isActiveReplica(recipient.getString("groupId")))) {
                assertEquals(com.mola.cmd.proxy.app.acp.task.dispatch.TaskDeliveryAdapter.DeliveryResult.Status.DISCARD,
                        adapter.deliver(target, new JSONObject(), "old task").getStatus());
            }
            com.mola.cmd.proxy.app.acp.talkto.model.TalkToTrace trace =
                    com.mola.cmd.proxy.app.acp.talkto.model.TalkToTrace.root();
            trace.setLocalReplyGroup("Robot[1]", oldGroup);
            String stale = dispatcher.deliver(new TalkToRequest("Robot[1]", "old reply", 0)
                    .withParentTrace(trace), "Robot", owner, primary, java.util.Collections.emptyList());
            assertTrue(stale, stale.contains("原发送会话已不可用"));
            String fresh = dispatcher.deliver(new TalkToRequest("Robot[1]", "fresh", 0),
                    "Robot", owner, primary, java.util.Collections.emptyList());
            assertFalse(fresh, fresh.contains("发送失败"));
        } finally {
            StarweaveSessionApiBridge.clear(manager);
            registry.closeAllForShutdown();
        }
    }

    private StarweaveSessionManager manager(AcpClientRegistry registry) throws Exception {
        AcpRobotParam robot = robot("Robot");
        return new StarweaveSessionManager("instance-test", registry,
                name -> "Robot".equals(name) ? robot : null,
                (groupId, client, configuredRobot) -> { },
                new StarweaveSessionIndex(temporary.newFolder("index")
                        .toPath().resolve("sessions.json")),
                new StarweaveSessionEventStore(64));
    }

    private AcpRobotParam robot(String name) {
        AcpRobotParam robot = new AcpRobotParam();
        robot.setName(name);
        robot.setWorkDir(temporary.getRoot().getAbsolutePath());
        return robot;
    }

    private static AcpClientRegistry registry(FakeFactory handler) throws Exception {
        Class<?> factoryType = Class.forName(
                "com.mola.cmd.proxy.app.acp.acpclient.AcpClientRegistry$ClientFactory");
        Object factory = Proxy.newProxyInstance(factoryType.getClassLoader(),
                new Class<?>[]{factoryType}, handler);
        Constructor<AcpClientRegistry> constructor =
                AcpClientRegistry.class.getDeclaredConstructor(factoryType);
        constructor.setAccessible(true);
        return constructor.newInstance(factory);
    }

    private static final class FakeFactory implements InvocationHandler {
        private final AtomicInteger sequence = new AtomicInteger();
        private volatile boolean failNextStart;
        private volatile long startDelayMillis;
        private volatile FakeClient lastCreated;

        @Override
        public synchronized Object invoke(Object proxy, Method method, Object[] args) {
            if (!"create".equals(method.getName())) {
                if ("toString".equals(method.getName())) return "FakeFactory";
                throw new UnsupportedOperationException(method.getName());
            }
            AcpClientIdentity identity;
            if (args[1] instanceof AcpClientIdentity) {
                identity = (AcpClientIdentity) args[1];
            } else {
                AcpRobotParam robot = (AcpRobotParam) args[2];
                identity = AcpClientIdentity.main(
                        (String) args[1], (String) args[1], robot.getName());
            }
            lastCreated = new FakeClient(identity, (AcpRobotParam) args[2],
                    sequence.incrementAndGet(), failNextStart, startDelayMillis);
            failNextStart = false;
            return lastCreated;
        }
    }

    private static final class FakeClient extends AcpClient {
        private final int sequence;
        private final boolean failStart;
        private final long startDelayMillis;
        private boolean forceNew;
        private String restoreSessionId;
        private boolean closed;
        private String sentMessage;
        private List<Map<String, String>> sentFiles;
        private int wakeRotations;

        private FakeClient(AcpClientIdentity identity, AcpRobotParam robot,
                           int sequence, boolean failStart, long startDelayMillis) {
            super(robot.getWorkDir(), identity, robot);
            this.sequence = sequence;
            this.failStart = failStart;
            this.startDelayMillis = startDelayMillis;
        }

        @Override
        public void setForceNewSession(boolean forceNewSession) {
            super.setForceNewSession(forceNewSession);
            this.forceNew = forceNewSession;
        }

        @Override
        public void setTargetRestoreSessionId(String targetRestoreSessionId) {
            super.setTargetRestoreSessionId(targetRestoreSessionId);
            this.restoreSessionId = targetRestoreSessionId;
        }

        @Override
        public void start() throws IOException {
            if (failStart) throw new IOException("planned start failure");
            if (startDelayMillis > 0L) {
                try {
                    Thread.sleep(startDelayMillis);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException("start interrupted", interrupted);
                }
            }
            setSessionId(restoreSessionId == null
                    ? "session-" + sequence : restoreSessionId);
            state.set(State.READY);
        }

        @Override
        protected void wakeRuntimeSession() throws IOException {
            if (!state.compareAndSet(State.SLEEP, State.READY)) {
                throw new IOException("unexpected state");
            }
            setSessionId("session-wake-" + sequence + "-" + (++wakeRotations));
        }

        private void markError() { state.set(State.ERROR); }

        private void scriptObservationReply() {
            writer = new BufferedWriter(new StringWriter());
            reader = new BufferedReader(new StringReader(
                    "{\"method\":\"session/update\",\"params\":{\"update\":{"
                    + "\"sessionUpdate\":\"agent_message_chunk\","
                    + "\"content\":{\"type\":\"text\",\"text\":\"已处理\"}}}}\n"
                    + "{\"id\":\"" + idCounter.get()
                    + "\",\"result\":{\"stopReason\":\"end_turn\"}}\n"));
        }

        private void sleepWithExpiredSession() throws Exception {
            com.mola.cmd.proxy.app.acp.AutoNewSessionConfig config =
                    new com.mola.cmd.proxy.app.acp.AutoNewSessionConfig();
            config.setEnabled(true);
            config.setIdleMinutes(1);
            getRobotParam().setAutoNewSession(config);
            java.lang.reflect.Field field = AcpClient.class.getDeclaredField("lastMessageAt");
            field.setAccessible(true);
            ((java.util.concurrent.atomic.AtomicLong) field.get(this))
                    .set(System.currentTimeMillis() - 120_000L);
            state.set(State.SLEEP);
        }

        @Override
        public void close() {
            closed = true;
            state.set(State.CLOSED);
        }

        @Override
        public void closeForShutdown() {
            close();
        }

        private void completePrompt() {
            state.set(State.READY);
        }

        @Override
        public void send(String userInput, List<Map<String, String>> files) {
            sentMessage = userInput;
            sentFiles = files;
            state.set(State.BUSY);
        }

        @Override
        public void send(String userInput, List<Map<String, String>> files,
                         PromptOptions options) {
            send(userInput, files);
        }
    }
}
