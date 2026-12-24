package com.mola.cmd.proxy.app.acp.memory;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.mola.cmd.proxy.app.utils.CmdProxyHome;
import okhttp3.HttpUrl;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;

public final class MemoryEmbeddingSettings {
    public static final String KEY = "memoryEmbedding";
    static final int MAX_DIMENSIONS = 16384;
    private static final String MASK = "********";
    private static final MemoryEmbeddingSettings OFF = new MemoryEmbeddingSettings(new JSONObject());
    private static MemoryEmbeddingSettings current = OFF;
    private static BasicFileAttributes stamp;

    final HttpUrl endpoint;
    final String apiKey;
    final String model;
    final Integer dimensions;
    final int vectorPercent;

    MemoryEmbeddingSettings(JSONObject config) {
        String base = config.getString("url");
        HttpUrl url = base == null ? null : HttpUrl.parse(base.trim());
        if (base != null && !base.trim().isEmpty() && (url == null || url.query() != null
                || url.fragment() != null || !url.username().isEmpty() || !url.password().isEmpty())) {
            throw new IllegalArgumentException("请输入有效的 HTTP 或 HTTPS Embedding URL");
        }
        if (url != null) {
            HttpUrl.Builder builder = url.newBuilder();
            if (url.encodedPath().endsWith("/")) builder.removePathSegment(url.pathSize() - 1);
            url = builder.build();
            if (!url.encodedPath().endsWith("/embeddings")) url = url.newBuilder().addPathSegment("embeddings").build();
        }
        endpoint = url;
        apiKey = config.getString("apiKey");
        if (apiKey != null && (apiKey.length() > 8192 || apiKey.chars().anyMatch(c -> c <= 32 || c >= 127))) {
            throw new IllegalArgumentException("Embedding API Key 格式无效");
        }
        String requestedModel = config.getString("model");
        model = requestedModel == null ? null : requestedModel.trim();
        if (model != null && model.length() > 256) throw new IllegalArgumentException("Embedding 模型名过长");
        dimensions = integer(config.get("dimensions"), 1, MAX_DIMENSIONS, "输出维度");
        Integer percent = integer(config.get("vectorPercent"), 0, 100, "向量比例");
        vectorPercent = configured() ? (percent == null ? 50 : percent) : 0;
    }

    private static Integer integer(Object value, int min, int max, String label) {
        if (value == null) return null;
        if (!(value instanceof Integer) || (Integer) value < min || (Integer) value > max) {
            throw new IllegalArgumentException(label + "必须是 " + min + "～" + max + " 的整数");
        }
        return (Integer) value;
    }

    boolean configured() {
        return endpoint != null && model != null && !model.trim().isEmpty()
                && apiKey != null && !apiKey.isEmpty() && !MASK.equals(apiKey);
    }

    boolean sameModel(MemoryEmbeddingSettings other) {
        return Objects.equals(endpoint, other.endpoint) && Objects.equals(model, other.model)
                && Objects.equals(dimensions, other.dimensions);
    }

    static synchronized MemoryEmbeddingSettings current() {
        Path path = CmdProxyHome.resolve("acpConfig.json");
        try {
            BasicFileAttributes stat = Files.readAttributes(path, BasicFileAttributes.class);
            if (stamp != null && stat.fileKey() != null && stat.size() == stamp.size()
                    && stamp.lastModifiedTime().equals(stat.lastModifiedTime())
                    && Objects.equals(stamp.fileKey(), stat.fileKey())) return current;
            JSONObject root = JSON.parseObject(new String(Files.readAllBytes(path), StandardCharsets.UTF_8));
            JSONObject section = root.getJSONObject(KEY);
            current = section == null ? OFF : new MemoryEmbeddingSettings(section);
            stamp = stat;
        } catch (IOException | RuntimeException ignored) {
            stamp = null;
            current = OFF;
        }
        return current;
    }

    public static void mask(JSONObject root) {
        JSONObject section = root.getJSONObject(KEY);
        if (section != null && section.getString("apiKey") != null && !section.getString("apiKey").isEmpty()) {
            section.put("apiKey", MASK);
        }
    }

    public static void merge(JSONObject submitted, JSONObject previous) {
        JSONObject old = previous.getJSONObject(KEY);
        if (!submitted.containsKey(KEY)) {
            if (old != null) submitted.put(KEY, old);
            return;
        }
        JSONObject section = submitted.getJSONObject(KEY);
        if (section == null) {
            submitted.remove(KEY);
            return;
        }
        MemoryEmbeddingSettings settings = readDraft(section, old);
        if (settings.configured()) {
            JSONObject stored = new JSONObject(true);
            stored.put("url", settings.endpoint.toString());
            stored.put("apiKey", settings.apiKey);
            stored.put("model", settings.model);
            if (settings.dimensions != null) stored.put("dimensions", settings.dimensions);
            stored.put("vectorPercent", settings.vectorPercent);
            submitted.put(KEY, stored);
        } else {
            if (settings.endpoint != null || (settings.model != null && !settings.model.trim().isEmpty())
                    || (settings.apiKey != null && !settings.apiKey.isEmpty())) {
                throw new IllegalArgumentException("请填写 Embedding URL、API Key 和模型名");
            }
            submitted.remove(KEY);
        }
    }

    private static MemoryEmbeddingSettings readDraft(JSONObject section, JSONObject old) {
        JSONObject resolved = new JSONObject(true);
        resolved.putAll(section);
        if (MASK.equals(resolved.getString("apiKey"))) {
            HttpUrl requested = new MemoryEmbeddingSettings(resolved).endpoint;
            HttpUrl saved = old == null ? null : new MemoryEmbeddingSettings(old).endpoint;
            if (requested == null || !requested.equals(saved)) {
                throw new IllegalArgumentException("修改 Embedding URL 后请重新输入 API Key");
            }
            resolved.put("apiKey", old.getString("apiKey"));
        }
        return new MemoryEmbeddingSettings(resolved);
    }

    public static int test(JSONObject draft) throws IOException {
        MemoryEmbeddingSettings settings = readDraft(draft, savedSection());
        if (!settings.configured()) throw new IllegalArgumentException("请填写 Embedding URL、API Key 和模型名");
        return MemoryEmbeddingClient.embedBatch(settings, java.util.Collections.singletonList("hello"))[0].length;
    }

    private static JSONObject savedSection() {
        MemoryEmbeddingSettings saved = current();
        if (!saved.configured()) return null;
        JSONObject section = new JSONObject();
        section.put("url", saved.endpoint.toString());
        section.put("apiKey", saved.apiKey);
        section.put("model", saved.model);
        if (saved.dimensions != null) section.put("dimensions", saved.dimensions);
        return section;
    }
}
