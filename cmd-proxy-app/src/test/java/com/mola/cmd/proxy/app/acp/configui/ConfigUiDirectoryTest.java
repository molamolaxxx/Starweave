package com.mola.cmd.proxy.app.acp.configui;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.junit.Test;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import static org.junit.Assert.*;

public class ConfigUiDirectoryTest {
    @Test public void checksAndCreatesExplicitPathsWithoutOverwritingFiles() throws Exception {
        Path root = Files.createTempDirectory("directory-api-");
        Path target = root.resolve("中文 project").resolve("nested");
        JSONObject request = new JSONObject(); request.put("path", target.toString());
        assertEquals("NOT_FOUND", DirectoryAccess.check(target.toString()).getString("code"));
        assertTrue(DirectoryAccess.create(request).getBooleanValue("ok"));
        assertEquals("AVAILABLE", DirectoryAccess.check(target.toString()).getString("code"));
        assertEquals("ALREADY_EXISTS", DirectoryAccess.create(request).getString("code"));
        Path file = root.resolve("file"); Files.write(file, new byte[]{42});
        request.put("path", file.toString());
        assertEquals("NOT_DIRECTORY", DirectoryAccess.check(file.toString()).getString("code"));
        assertEquals("ALREADY_EXISTS", DirectoryAccess.create(request).getString("code"));
        assertArrayEquals(new byte[]{42}, Files.readAllBytes(file));
        assertFalse(DirectoryAccess.check("\u0000").getBooleanValue("ok"));
        assertFalse(DirectoryAccess.check(" ").getBooleanValue("ok"));
        assertEquals("ACCESS_DENIED", DirectoryAccess.failure(new AccessDeniedException("test")).getString("code"));
    }

    @Test public void childCreationRejectsTraversalAndDoesNotCreateMissingParents() throws Exception {
        Path root = Files.createTempDirectory("directory-child-");
        JSONObject request = new JSONObject(); request.put("parent", root.toString());
        for (String name : new String[]{"", " ", ".", "..", "../outside", "a/b", "a\\b", "/absolute"}) {
            request.put("name", name);
            assertEquals(name, "INVALID_PATH", DirectoryAccess.create(request).getString("code"));
        }
        request.put("name", "new folder");
        assertTrue(DirectoryAccess.create(request).getBooleanValue("ok"));
        assertEquals("ALREADY_EXISTS", DirectoryAccess.create(request).getString("code"));
        request.put("parent", root.resolve("missing").toString());
        assertEquals("NOT_FOUND", DirectoryAccess.create(request).getString("code"));
        assertFalse(Files.exists(root.resolve("missing")));
    }

    @Test public void protectedHttpRoutesReturnStructuredErrorsAndBrowseCreatedDirectory() throws Exception {
        ConfigUiServer server = new ConfigUiServer(0, () -> {}, ignored -> {});
        Path root = Files.createTempDirectory("directory-http-");
        try {
            server.start();
            JSONObject request = new JSONObject(); request.put("parent", root.toString()); request.put("name", "中文 space");
            JSONObject created = call(server, "/api/create-dir", "POST", request.toJSONString(), 200);
            String query = "?path=" + URLEncoder.encode(created.getString("path"), "UTF-8");
            assertTrue(call(server, "/api/check-dir" + query, "GET", null, 200).getBooleanValue("ok"));
            assertEquals(root.toString(), call(server, "/api/browse-dir" + query, "GET", null, 200).getString("parent"));
            assertEquals("ALREADY_EXISTS", call(server, "/api/create-dir", "POST", request.toJSONString(), 422).getString("code"));
            assertEquals("INVALID_PATH", call(server, "/api/create-dir", "POST", "{bad json", 422).getString("code"));
            assertEquals("NOT_FOUND", call(server, "/api/check-dir?path=" + URLEncoder.encode(root.resolve("missing").toString(), "UTF-8"), "GET", null, 200).getString("code"));
            assertNotNull(call(server, "/api/browse-dir?path=" + URLEncoder.encode(root.resolve("missing").toString(), "UTF-8"), "GET", null, 200).getString("error"));
            call(server, "/api/create-dir", "GET", null, 405);
            call(server, "/api/check-dir", "POST", "{}", 405);
            Path remoteOnly = root.resolve("must-not-be-created-locally");
            request.clear(); request.put("path", remoteOnly.toString());
            assertEquals("INSTANCE_NOT_FOUND", call(server, "/api/create-dir?instance=missing-directory-test-environment",
                    "POST", request.toJSONString(), 404).getString("code"));
            assertFalse(Files.exists(remoteOnly));
        } finally { server.stop(); }
    }

    private JSONObject call(ConfigUiServer server, String route, String method, String body, int status) throws Exception {
        HttpURLConnection connection = (HttpURLConnection)new URL("http://127.0.0.1:" + server.getBoundPort() + route).openConnection();
        connection.setConnectTimeout(5000); connection.setReadTimeout(5000); connection.setRequestMethod(method);
        if (body != null) {
            connection.setDoOutput(true); connection.setRequestProperty("Content-Type", "application/json");
            try (OutputStream output = connection.getOutputStream()) { output.write(body.getBytes(StandardCharsets.UTF_8)); }
        }
        try {
            assertEquals(route, status, connection.getResponseCode());
            if (status == 405) return null;
            InputStream input = status < 400 ? connection.getInputStream() : connection.getErrorStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream(); byte[] buffer = new byte[4096]; int count;
            try (InputStream stream = input) { while ((count = stream.read(buffer)) != -1) out.write(buffer, 0, count); }
            return JSON.parseObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
        } finally { connection.disconnect(); }
    }
}
