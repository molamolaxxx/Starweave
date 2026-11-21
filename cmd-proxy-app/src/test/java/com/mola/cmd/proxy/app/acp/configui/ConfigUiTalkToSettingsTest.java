package com.mola.cmd.proxy.app.acp.configui;

import com.alibaba.fastjson.JSON;
import com.mola.cmd.proxy.app.utils.CmdProxyHome;
import org.junit.Test;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import static org.junit.Assert.*;

public class ConfigUiTalkToSettingsTest {
    @Test public void validatesAndPersistsAgentPolicyWithoutChangingChannelPolicy() throws Exception {
        Path config = CmdProxyHome.resolve("acpConfig.json");
        byte[] previous = Files.exists(config) ? Files.readAllBytes(config) : null;
        ConfigUiServer server = new ConfigUiServer(0, () -> {}, ignored -> {});
        try {
            server.start();
            for (String mode : new String[]{"QUEUE", "INTERRUPT"}) {
                String version = currentVersion(server);
                assertEquals(200, post(server, "{\"_configVersion\":\"" + version
                        + "\",\"talkTo\":{\"busyMode\":\"" + mode + "\"},"
                        + "\"channels\":[{\"id\":\"channel\",\"enabled\":false,\"userBehavior\":\"QUEUE\"}]}"));
                assertEquals(409, post(server, "{\"_configVersion\":\"" + version
                        + "\",\"talkTo\":{\"busyMode\":\"QUEUE\"}}"));
                com.alibaba.fastjson.JSONObject saved = JSON.parseObject(new String(Files.readAllBytes(config), StandardCharsets.UTF_8));
                assertEquals(mode, saved.getJSONObject("talkTo").getString("busyMode"));
                assertEquals("QUEUE", saved.getJSONArray("channels").getJSONObject(0).getString("userBehavior"));
            }
            byte[] accepted = Files.readAllBytes(config);
            for (String mode : new String[]{"\"unknown\"", "true", "7", "null"}) {
                assertEquals(400, post(server, "{\"talkTo\":{\"busyMode\":" + mode + "}}"));
                assertArrayEquals(accepted, Files.readAllBytes(config));
            }
        } finally {
            server.stop();
            if (previous == null) Files.deleteIfExists(config); else Files.write(config, previous);
        }
    }
    private static String currentVersion(ConfigUiServer server) throws Exception {
        try (InputStream input = new URL("http://127.0.0.1:" + server.getBoundPort()
                + "/api/config").openStream()) {
            com.alibaba.fastjson.JSONObject snapshot = JSON.parseObject(input,
                    com.alibaba.fastjson.JSONObject.class);
            return snapshot.getString("_configVersion");
        }
    }

    private static int post(ConfigUiServer server, String body) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL("http://127.0.0.1:"
                + server.getBoundPort() + "/api/config").openConnection();
        connection.setConnectTimeout(5000); connection.setReadTimeout(5000);
        connection.setRequestMethod("POST"); connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type", "application/json");
        try (OutputStream output = connection.getOutputStream()) { output.write(body.getBytes(StandardCharsets.UTF_8)); }
        try { return connection.getResponseCode(); } finally { connection.disconnect(); }
    }
}
