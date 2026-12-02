package com.mola.cmd.proxy.app.acp.configui;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.mola.cmd.proxy.app.acp.common.InstanceRegistry;
import com.mola.cmd.proxy.app.acp.registry.RegistryManager;
import com.mola.cmd.proxy.app.acp.task.api.TaskApiBridge;
import com.mola.cmd.proxy.app.acp.task.api.TaskRestHandler;
import com.mola.cmd.proxy.app.acp.task.service.TaskService;
import com.mola.cmd.proxy.app.acp.task.service.TaskNotifications;
import com.sun.net.httpserver.HttpServer;
import com.mola.cmd.proxy.app.utils.CmdProxyHome;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.OutputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class TaskNotificationHttpTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @Test public void authenticatedBrowserStreamReceivesFreshAssignmentAndRejectsCrossSiteAccess() throws Exception {
        String instance = CmdProxyHome.instanceId();
        try (TaskService service = new TaskService(temporary.newFolder().toPath(), instance)) {
            ConfigUiServer server = new ConfigUiServer(0, () -> { }, ignored -> { });
            TaskApiBridge.install(service);
            try {
                server.start();
                String baseUrl = "http://127.0.0.1:" + server.getBoundPort() + TaskRestHandler.PREFIX;
                try (Socket crossSite = new Socket("127.0.0.1", server.getBoundPort())) {
                    crossSite.setSoTimeout(4000);
                    String request = "GET " + TaskRestHandler.PREFIX + "/notifications HTTP/1.1\r\n"
                            + "Host: 127.0.0.1:" + server.getBoundPort() + "\r\n"
                            + "Sec-Fetch-Site: cross-site\r\nConnection: close\r\n\r\n";
                    crossSite.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
                    crossSite.getOutputStream().flush();
                    BufferedReader response = new BufferedReader(new InputStreamReader(
                            crossSite.getInputStream(), StandardCharsets.US_ASCII));
                    assertTrue(response.readLine().contains(" 403 "));
                }

                service.create(JSON.parseObject("{name:'离线分配',creatorName:'用户',requestId:'old',target:{type:'ADMIN'}}"));
                HttpURLConnection stream = (HttpURLConnection) new URL(baseUrl + "/notifications?scope=" + instance)
                        .openConnection();
                stream.setReadTimeout(4000);
                try (BufferedReader input = new BufferedReader(new InputStreamReader(stream.getInputStream(), StandardCharsets.UTF_8))) {
                    assertTrue(stream.getContentType().startsWith("text/event-stream"));
                    assertEquals(": ready", input.readLine());
                    assertEquals("", input.readLine());
                    JSONObject task = service.create(JSON.parseObject("{name:'在线分配',creatorName:'用户',requestId:'new',target:{type:'ADMIN'}}"))
                            .getJSONObject("task");
                    assertEquals("event: task-assigned", input.readLine());
                    String data = input.readLine();
                    assertTrue(data.startsWith("data: "));
                    JSONObject event = JSON.parseObject(data.substring(6));
                    assertEquals(task.getString("id"), event.getString("taskId"));
                    assertEquals(instance, event.getString("instanceId"));
                } finally {
                    stream.disconnect();
                }
            } finally {
                server.stop();
                TaskApiBridge.clear(service);
            }
        }
    }

    @Test(timeout = 65000)
    public void centerRelaysRegisteredHostsUsingTheIdItsClientCanOpen() throws Exception {
        String source = "original-local-instance";
        Path centerRegistry = temporary.newFolder("center-registry").toPath();
        RegistryManager[] centerManager = new RegistryManager[1];
        ConfigUiServer center = new ConfigUiServer(0, () -> { }, ignored -> { }) {
            @Override RegistryManager createRegistryManager(int port) throws IOException {
                return centerManager[0] = new RegistryManager(centerRegistry, port, CmdProxyHome.instanceId());
            }
        };
        HttpServer localHttp = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        CountDownLatch subscribed = new CountDownLatch(1);
        String notificationPath = TaskRestHandler.PREFIX + "/notifications";
        try (TaskService tasks = new TaskService(temporary.newFolder("local-tasks").toPath(), source);
             RegistryManager local = new RegistryManager(temporary.newFolder("local-registry").toPath(),
                     localHttp.getAddress().getPort(), source)) {
            localHttp.createContext("/api/registry/", local::handleControl);
            localHttp.createContext("/api/registry/access", local::handleAccess);
            localHttp.createContext(notificationPath, exchange -> {
                if (!local.allowEnvironmentAccess(exchange)) {
                    exchange.close();
                    return;
                }
                try (TaskNotifications.Subscription notifications = tasks.notifications().subscribe()) {
                    exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                    exchange.sendResponseHeaders(200, 0);
                    try (OutputStream output = exchange.getResponseBody()) {
                        output.write(("event: task-assigned\ndata: {\"instanceId\":\"another-local-instance\"}\n\n")
                                .getBytes(StandardCharsets.UTF_8));
                        output.flush();
                        subscribed.countDown();
                        String event = notifications.await(10);
                        output.write(("event: task-assigned\ndata: " + event + "\n\n").getBytes(StandardCharsets.UTF_8));
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } finally {
                    exchange.close();
                }
            });
            localHttp.start();
            center.start();
            int tunnelPort;
            try (ServerSocket port = new ServerSocket(0)) { tunnelPort = port.getLocalPort(); }
            JSONObject centerSettings = new JSONObject();
            centerSettings.put("serverEnabled", true);
            centerSettings.put("tunnelPort", tunnelPort);
            centerManager[0].configure(centerSettings);

            String base = "http://127.0.0.1:" + center.getBoundPort();
            local.start();
            JSONObject localSettings = new JSONObject();
            localSettings.put("clientEnabled", true);
            localSettings.put("centerUrl", base);
            localSettings.put("accessPassword", "relay-test-password");
            local.configure(localSettings);

            InstanceRegistry.InstanceInfo remote = null;
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
            while (remote == null && System.nanoTime() < deadline) {
                remote = centerManager[0].environments().stream().filter(environment -> environment.online
                        && source.equals(environment.sourceInstanceId)).findFirst().orElse(null);
                if (remote == null) Thread.sleep(100);
            }
            assertNotNull("Local environment must be registered and online", remote);
            assertNotEquals(source, remote.instanceId);
            try (okhttp3.Response unauthorized = new okhttp3.OkHttpClient().newCall(new okhttp3.Request.Builder()
                    .url(base + notificationPath + "?instance=" + remote.instanceId).build()).execute()) {
                assertEquals(401, unauthorized.code());
            }
            String cookie;
            try (okhttp3.Response authorized = new okhttp3.OkHttpClient().newCall(new okhttp3.Request.Builder()
                    .url(base + "/api/registry/access?instance=" + remote.instanceId)
                    .header("Origin", base)
                    .post(okhttp3.RequestBody.create(okhttp3.MediaType.parse("application/json"),
                            "{\"password\":\"relay-test-password\"}")).build()).execute()) {
                assertEquals(200, authorized.code());
                assertNotNull(authorized.header("Set-Cookie"));
                cookie = authorized.header("Set-Cookie").split(";", 2)[0];
            }
            HttpURLConnection stream = (HttpURLConnection) new URL(base + notificationPath + "?scope=" + remote.instanceId)
                    .openConnection();
            stream.setRequestProperty("Cookie", cookie);
            stream.setReadTimeout(7000);
            try (BufferedReader input = new BufferedReader(new InputStreamReader(stream.getInputStream(), StandardCharsets.UTF_8))) {
                assertEquals(": ready", input.readLine());
                assertEquals("", input.readLine());
                assertTrue(subscribed.await(5, TimeUnit.SECONDS));
                JSONObject task = tasks.create(JSON.parseObject("{name:'远程待办',creatorName:'用户',requestId:'remote',target:{type:'ADMIN'}}"))
                        .getJSONObject("task");
                assertEquals("event: task-assigned", input.readLine());
                JSONObject event = JSON.parseObject(input.readLine().substring(6));
                assertEquals(remote.instanceId, event.getString("instanceId"));
                assertEquals(task.getString("id"), event.getString("taskId"));
                assertNotNull(event.getString("eventId"));
            } finally {
                stream.disconnect();
            }
        } finally {
            center.stop();
            localHttp.stop(0);
        }
    }

}
