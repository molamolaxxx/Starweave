package com.mola.cmd.proxy.app.acp.memory;

import com.alibaba.fastjson.JSONObject;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mola.cmd.proxy.app.acp.memory.model.MemoryEntry;
import com.mola.cmd.proxy.app.acp.memory.model.MemoryIndex;
import com.sun.net.httpserver.HttpServer;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class MemoryEmbeddingTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void masksSavedKeyAndRequiresNewKeyForChangedEndpoint() {
        JSONObject previous = new JSONObject();
        previous.put(MemoryEmbeddingSettings.KEY, draft("https://old.example/v1"));
        JSONObject submitted = new JSONObject();
        submitted.put(MemoryEmbeddingSettings.KEY, draft("https://old.example/v1/embeddings"));
        MemoryEmbeddingSettings.mask(submitted);
        assertEquals("********", submitted.getJSONObject(MemoryEmbeddingSettings.KEY).getString("apiKey"));
        MemoryEmbeddingSettings.merge(submitted, previous);
        JSONObject stored = submitted.getJSONObject(MemoryEmbeddingSettings.KEY);
        assertEquals(50, stored.getIntValue("vectorPercent"));
        assertEquals("test-key", stored.getString("apiKey"));
        stored.put("vectorPercent", 0);
        MemoryEmbeddingSettings.merge(submitted, previous);
        assertEquals(0, submitted.getJSONObject(MemoryEmbeddingSettings.KEY).getIntValue("vectorPercent"));
        MemoryEmbeddingSettings.mask(submitted);
        submitted.getJSONObject(MemoryEmbeddingSettings.KEY).put("url", "https://new.example/v1");
        try {
            MemoryEmbeddingSettings.merge(submitted, previous);
            fail("A masked key cannot be sent to a new endpoint");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("API Key"));
        }
    }

    @Test
    public void indexesByStableIdAndContentThenFallsBackOnProviderFailure() throws Exception {
        AtomicInteger batch = new AtomicInteger();
        AtomicInteger singles = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/embeddings", exchange -> {
            JsonObject request = JsonParser.parseReader(new InputStreamReader(
                    exchange.getRequestBody(), StandardCharsets.UTF_8)).getAsJsonObject();
            JsonArray inputs = request.getAsJsonArray("input");
            if (!"Bearer test-key".equals(exchange.getRequestHeaders().getFirst("Authorization"))
                    || !"float".equals(request.get("encoding_format").getAsString())
                    || (request.has("dimensions") && request.get("dimensions").getAsInt() != 2)
                    || (inputs.size() == 1 && inputs.get(0).getAsString().equals("unavailable"))) {
                exchange.sendResponseHeaders(400, -1);
                exchange.close();
                return;
            }
            if (inputs.size() > 1) batch.incrementAndGet();
            else singles.incrementAndGet();
            if (inputs.size() == 1 && inputs.get(0).getAsString().equals("slow-query")) {
                try {
                    Thread.sleep(120);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
            JsonArray data = new JsonArray();
            for (int i = inputs.size() - 1; i >= 0; i--) {
                boolean other = inputs.get(i).getAsString().contains("Other");
                JsonObject item = new JsonObject();
                item.addProperty("index", i);
                JsonArray vector = new JsonArray();
                vector.add(other ? 0 : 3);
                vector.add(other ? 4 : 0);
                item.add("embedding", vector);
                data.add(item);
            }
            JsonObject response = new JsonObject();
            response.add("data", data);
            byte[] body = response.toString().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (java.io.OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            JSONObject request = draft(url);
            MemoryEmbeddingSettings settings = settings(request);
            float[][] vectors = MemoryEmbeddingClient.embed(settings, Arrays.asList("Same", "Other"));
            assertArrayEquals(new float[]{1, 0}, vectors[0], 0f);
            assertArrayEquals(new float[]{0, 1}, vectors[1], 0f);

            request.put("dimensions", 2);
            final MemoryEmbeddingSettings configured = settings(request);
            Path index = temporary.newFolder().toPath().resolve("MEMORY_INDEX.json");
            MemoryEntry relevant = entry("a", "Same"), other = entry("b", "Other");
            List<MemoryEntry> documents = Arrays.asList(relevant, other);
            writeIndex(index, documents);
            assertEquals("missing", MemoryVectors.search(index, MemoryVectors.documents(documents), "query", () -> configured).status);
            assertEquals(1, batch.get());
            MemoryVectors.enqueue(index, () -> configured, false);
            MemoryVectors.Result ready = awaitReady(index, documents, configured);
            assertEquals(1.0, ready.scores.get("a"), .00001);
            assertEquals(0.0, ready.scores.get("b"), .00001);
            assertEquals(2, batch.get());

            for (int i = 0; i < 9; i++) {
                MemoryVectors.search(index.resolveSibling("cold-" + i), MemoryVectors.documents(documents),
                        "", () -> configured);
            }
            assertEquals("ready", MemoryVectors.search(index, MemoryVectors.documents(documents),
                    "query", () -> configured).status);
            assertEquals(2, batch.get());

            relevant.setSummary("Updated summary");
            writeIndex(index, documents);
            MemoryVectors.Result partial = MemoryVectors.search(index, MemoryVectors.documents(documents),
                    "query", () -> configured);
            assertEquals("partial", partial.status);
            assertEquals(Collections.singleton("b"), partial.scores.keySet());
            MemoryVectors.enqueue(index, () -> configured, true);
            awaitReady(index, documents, configured);
            assertTrue(singles.get() >= 3);
            assertEquals(2, batch.get());
            MemoryVectors.Result remaining = MemoryVectors.search(index,
                    MemoryVectors.documents(Collections.singletonList(other)), "query", () -> configured);
            assertEquals(Collections.singleton("b"), remaining.scores.keySet());
            java.util.concurrent.ExecutorService callers = java.util.concurrent.Executors.newFixedThreadPool(6);
            try {
                List<java.util.concurrent.Future<MemoryVectors.Result>> checks = new ArrayList<>();
                java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
                for (int i = 0; i < 6; i++) {
                    checks.add(callers.submit(() -> {
                        start.await();
                        return MemoryVectors.search(index, MemoryVectors.documents(documents),
                                "slow-query", () -> configured);
                    }));
                }
                start.countDown();
                for (java.util.concurrent.Future<MemoryVectors.Result> check : checks) {
                    assertEquals("ready", check.get(4, java.util.concurrent.TimeUnit.SECONDS).status);
                }
            } finally {
                callers.shutdownNow();
            }
            assertEquals("unavailable", MemoryVectors.search(index, MemoryVectors.documents(documents),
                    "unavailable", () -> configured).status);
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void fusionProtectsExactTextAndOnlyRanksTheCandidatesItReceives() {
        MemoryEntry weak = entry("weak", "Weak"), exact = entry("exact", "Exact"), semantic = entry("semantic", "Semantic");
        Map<String, Double> scores = new HashMap<>();
        scores.put("weak", .2);
        scores.put("exact", .1);
        scores.put("semantic", .9);
        MemoryVectors.Result vectors = new MemoryVectors.Result("ready", 3, 3, 60, scores);
        Set<MemoryEntry> text = new HashSet<>(Arrays.asList(weak, exact));
        assertEquals(Arrays.asList(exact, weak), new MemoryHybridRecall(Arrays.asList(weak, exact), text,
                Collections.singleton(exact), vectors, 20).ranked);
        assertEquals(Arrays.asList(exact, weak, semantic),
                new MemoryHybridRecall(Arrays.asList(weak, exact, semantic), text,
                        Collections.singleton(exact), vectors, 20).ranked);
        assertEquals(Arrays.asList(exact, semantic, weak),
                new MemoryHybridRecall(Arrays.asList(weak, exact, semantic), text,
                        Collections.singleton(exact), new MemoryVectors.Result("ready", 3, 3, 100, scores), 20).ranked);
    }

    private MemoryVectors.Result awaitReady(Path path, List<MemoryEntry> docs,
                                            MemoryEmbeddingSettings settings) throws Exception {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(8);
        MemoryVectors.Result result;
        do {
            result = MemoryVectors.search(path, MemoryVectors.documents(docs), "query", () -> settings);
            if ("ready".equals(result.status) && Files.isRegularFile(path.resolveSibling(".memory-vectors.bin"))) {
                return result;
            }
            Thread.sleep(20);
        } while (System.nanoTime() < deadline);
        fail("Vector index did not become ready: " + result.status);
        return result;
    }

    private static void writeIndex(Path index, List<MemoryEntry> entries) throws Exception {
        MemoryIndex snapshot = new MemoryIndex();
        snapshot.getMemories().addAll(entries);
        Files.write(index, new com.google.gson.Gson().toJson(snapshot).getBytes(StandardCharsets.UTF_8));
    }

    private static MemoryEmbeddingSettings settings(JSONObject draft) {
        return new MemoryEmbeddingSettings(draft);
    }

    private static JSONObject draft(String url) {
        JSONObject result = new JSONObject();
        result.put("url", url);
        result.put("apiKey", "test-key");
        result.put("model", "test-model");
        return result;
    }

    private static MemoryEntry entry(String id, String title) {
        MemoryEntry result = new MemoryEntry();
        result.setId(id);
        result.setTitle(title);
        return result;
    }
}
