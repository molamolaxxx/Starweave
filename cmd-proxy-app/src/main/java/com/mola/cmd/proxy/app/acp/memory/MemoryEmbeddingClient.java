package com.mola.cmd.proxy.app.acp.memory;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import okhttp3.*;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.TimeUnit;

final class MemoryEmbeddingClient {
    private static final MediaType JSON = MediaType.parse("application/json");
    private static final OkHttpClient QUERY_CLIENT = new OkHttpClient.Builder()
            .callTimeout(2500, TimeUnit.MILLISECONDS)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .build();
    private static final OkHttpClient BUILD_CLIENT = QUERY_CLIENT.newBuilder().callTimeout(12, TimeUnit.SECONDS).build();

    private MemoryEmbeddingClient() {}

    static float[][] embed(MemoryEmbeddingSettings settings, List<String> inputs) throws IOException {
        return embed(settings, inputs, QUERY_CLIENT, 0);
    }

    static float[][] embedBatch(MemoryEmbeddingSettings settings, List<String> inputs) throws IOException {
        return embed(settings, inputs, BUILD_CLIENT, 0);
    }

    static float[] embedQuery(MemoryEmbeddingSettings settings, String query, long remainingNanos) throws IOException {
        return embed(settings, java.util.Collections.singletonList(query), QUERY_CLIENT, remainingNanos)[0];
    }

    private static float[][] embed(MemoryEmbeddingSettings settings, List<String> inputs,
                                   OkHttpClient client, long remainingNanos) throws IOException {
        JsonObject payload = new JsonObject();
        payload.add("input", new Gson().toJsonTree(inputs));
        payload.addProperty("model", settings.model);
        payload.addProperty("encoding_format", "float");
        if (settings.dimensions != null) payload.addProperty("dimensions", settings.dimensions);
        Request request = new Request.Builder().url(settings.endpoint)
                .header("Authorization", "Bearer " + settings.apiKey)
                .post(RequestBody.create(JSON, payload.toString())).build();
        Call call = client.newCall(request);
        if (remainingNanos > 0) call.timeout().timeout(remainingNanos, TimeUnit.NANOSECONDS);
        try (Response response = call.execute()) {
            if (!response.isSuccessful()) throw new IOException("Embedding 服务返回 HTTP " + response.code());
            if (response.body() == null) throw new IOException("Embedding 服务未返回数据");
            // Bounded even if a provider omits Content-Length.
            int max = 12 * 1024 * 1024;
            okio.BufferedSource source = response.body().source();
            if (source.request(max + 1L)) throw new IOException("Embedding 响应过大");
            return vectors(JsonParser.parseString(source.readUtf8()).getAsJsonObject(),
                    inputs.size(), settings.dimensions);
        } catch (RuntimeException invalid) {
            throw new IOException("Embedding 响应格式无效");
        }
    }

    private static float[][] vectors(JsonObject response, int size, Integer expected) throws IOException {
        JsonArray rows = response.getAsJsonArray("data");
        if (rows.size() != size) throw new IOException("Embedding 返回条数与输入不一致");
        float[][] result = new float[size][];
        int dimension = expected == null ? 0 : expected;
        for (JsonElement item : rows) {
            JsonObject row = item.getAsJsonObject();
            String indexValue = row.get("index").getAsString();
            int index = Integer.parseInt(indexValue);
            JsonArray values = row.getAsJsonArray("embedding");
            if (index < 0 || index >= size || result[index] != null || values.size() < 1
                    || values.size() > MemoryEmbeddingSettings.MAX_DIMENSIONS
                    || (dimension != 0 && values.size() != dimension)) {
                throw new IOException("Embedding 返回索引或维度无效");
            }
            dimension = values.size();
            float[] vector = new float[dimension];
            double sum = 0;
            for (int i = 0; i < dimension; i++) {
                JsonElement value = values.get(i);
                if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
                    throw new IOException("Embedding 向量包含非数值");
                }
                float component = value.getAsFloat();
                vector[i] = component;
                sum += (double) component * component;
            }
            if (!Double.isFinite(sum) || sum == 0) throw new IOException("Embedding 向量无效");
            double norm = Math.sqrt(sum);
            for (int i = 0; i < dimension; i++) vector[i] /= norm;
            result[index] = vector;
        }
        return result;
    }
}
