package com.mola.cmd.proxy.app.acp.configui;

import com.sun.net.httpserver.HttpServer;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.*;

public class JarUpdateSourceTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void readsLatestSavedDirectoryForEachCheck() throws Exception {
        Path path = folder.getRoot().toPath().resolve("acpConfig.json");
        String expected = "https://gitee.com/molamolaxxx/cmd-proxy-releases/releases/download/latest/cmd-proxy.jar";
        assertEquals(expected, JarUpdateSource.jarUrl(path));
        for (String raw : new String[]{"{}", "{\"appUpdateUrl\":\"  \"}"}) {
            Files.write(path, raw.getBytes(StandardCharsets.UTF_8));
            assertEquals(expected, JarUpdateSource.jarUrl(path));
        }
        Files.write(path, "{\"appUpdateUrl\":\" https://106.54.193.10/download/// \"}".getBytes(StandardCharsets.UTF_8));
        assertEquals("https://106.54.193.10/download/cmd-proxy.jar", JarUpdateSource.jarUrl(path));
    }

    @Test public void rejectsInvalidSources() {
        for (Object value : new Object[]{4, "ftp://example.org", "file:///app", "/app", "https://",
                "https://u:p@host", "http://host:70000", "http://host?a", "https://host/#x"}) {
            try {
                JarUpdateSource.directory(value);
                fail(value.toString());
            } catch (IllegalArgumentException expected) {
                assertTrue(expected.getMessage().contains("应用更新地址"));
            }
        }
    }

    @Test public void followsTwoRedirectsForBothFilesAndStopsLoops() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            if (path.startsWith("/files/")) {
                exchange.sendResponseHeaders(200, 1);
                exchange.getResponseBody().write(path.endsWith(".md5") ? 1 : 2);
            } else {
                String target = path.startsWith("/download/") ? path.replace("/download/", "/next/")
                        : base + path.replace("/next/", "/files/");
                exchange.getResponseHeaders().set("Location", target);
                exchange.sendResponseHeaders(302, -1);
            }
            exchange.close();
        });
        server.start();
        try {
            for (String suffix : new String[]{".md5", ""}) {
                HttpURLConnection conn = JarUpdateSource.open(base + "/download/cmd-proxy.jar" + suffix, 1000);
                try {
                    assertEquals(suffix.isEmpty() ? 2 : 1, conn.getInputStream().read());
                } finally {
                    conn.disconnect();
                }
            }
            try {
                JarUpdateSource.open(base + "/loop", 1000);
                fail("redirect loop");
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains("重定向"));
            }
        } finally {
            server.stop(0);
        }
    }
}
