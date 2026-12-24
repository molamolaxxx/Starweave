package com.mola.cmd.proxy.app.acp.configui;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

final class JarUpdateSource {
    static final String SETTING = "appUpdateUrl";
    static final String DEFAULT = "https://gitee.com/molamolaxxx/cmd-proxy-releases/releases/download/latest";

    private JarUpdateSource() {}

    // Resolve once per check so a settings change cannot mix two sources.
    static String jarUrl(Path configPath) throws IOException {
        JSONObject config = Files.exists(configPath)
                ? JSON.parseObject(new String(Files.readAllBytes(configPath), StandardCharsets.UTF_8)) : null;
        return directory(config == null ? null : config.get(SETTING)) + "/cmd-proxy.jar";
    }

    static String directory(Object value) {
        if (value == null) return DEFAULT;
        if (value instanceof String) {
            String url = ((String) value).trim();
            if (url.isEmpty()) return DEFAULT;
            try {
                URI uri = new URI(url);
                int port = uri.getPort();
                if (("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                        && uri.getHost() != null && uri.getUserInfo() == null
                        && !uri.getRawAuthority().endsWith(":") && port != 0 && port <= 65535
                        && uri.getQuery() == null && uri.getFragment() == null) {
                    return url.replaceFirst("/+$", "");
                }
            } catch (URISyntaxException ignored) {
                // Report the same validation error without echoing credentials.
            }
        }
        throw new IllegalArgumentException("应用更新地址须为 HTTP 或 HTTPS 目录，不能包含账号、密码、查询参数或片段");
    }

    static HttpURLConnection open(String address, int readTimeout) throws IOException {
        URL url = new URL(address);
        for (int redirects = 0; redirects <= 5; redirects++) {
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(readTimeout);
            conn.setUseCaches(false);
            conn.setInstanceFollowRedirects(false);
            try {
                int code = conn.getResponseCode();
                if (code != 301 && code != 302 && code != 303 && code != 307 && code != 308) return conn;
                String location = conn.getHeaderField("Location");
                if (location == null || location.trim().isEmpty()) throw new IOException("更新重定向缺少地址");
                URL next = new URL(url, location);
                if (next.getUserInfo() != null || !("https".equals(next.getProtocol())
                        || ("http".equals(url.getProtocol()) && "http".equals(next.getProtocol())))) {
                    throw new IOException("不安全的更新重定向");
                }
                url = next;
            } catch (IOException | RuntimeException e) {
                conn.disconnect();
                throw e;
            }
            conn.disconnect();
        }
        throw new IOException("更新重定向次数过多");
    }
}
