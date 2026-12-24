package com.mola.cmd.proxy.app.acp.memory;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mola.cmd.proxy.app.acp.memory.model.DreamAction;
import com.mola.cmd.proxy.app.acp.memory.model.MemoryAction;
import com.mola.cmd.proxy.app.acp.memory.model.MemoryEntry;
import com.mola.cmd.proxy.app.acp.memory.model.MemoryIndex;
import com.mola.cmd.proxy.app.acp.memory.model.MemoryConfig;
import com.sun.net.httpserver.HttpServer;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

import static org.junit.Assert.*;

public class MemoryVectorCommitTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test(timeout = 35000)
    public void extractionAndDreamScheduleVectorsWithoutRunningRecall() throws Exception {
        Path home = temporary.newFolder("instance").toPath();
        List<List<String>> requests = Collections.synchronizedList(new ArrayList<>());
        HttpServer upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/v1/embeddings", request -> {
            JsonArray inputs = JsonParser.parseReader(new InputStreamReader(request.getRequestBody(), StandardCharsets.UTF_8))
                    .getAsJsonObject().getAsJsonArray("input");
            List<String> texts = new ArrayList<>();
            JsonArray rows = new JsonArray();
            for (int i = 0; i < inputs.size(); i++) {
                texts.add(inputs.get(i).getAsString());
                JsonObject row = new JsonObject();
                row.addProperty("index", i);
                JsonArray vector = new JsonArray();
                vector.add(1);
                vector.add(0);
                row.add("embedding", vector);
                rows.add(row);
            }
            requests.add(texts);
            JsonObject result = new JsonObject();
            result.add("data", rows);
            byte[] response = result.toString().getBytes(StandardCharsets.UTF_8);
            request.sendResponseHeaders(200, response.length);
            try (OutputStream output = request.getResponseBody()) {
                output.write(response);
            }
        });
        upstream.start();
        try {
            JsonObject settings = new JsonObject();
            settings.addProperty("url", "http://127.0.0.1:" + upstream.getAddress().getPort() + "/v1");
            settings.addProperty("apiKey", "local-test-key");
            settings.addProperty("model", "local-test-model");
            JsonObject config = new JsonObject();
            config.add("memoryEmbedding", settings);
            Files.write(home.resolve("acpConfig.json"), config.toString().getBytes(StandardCharsets.UTF_8));
            Path log = home.resolve("probe.log");
            ProcessBuilder process = new ProcessBuilder(Paths.get(System.getProperty("java.home"), "bin", "java").toString(),
                    "-cp", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                    Probe.class.getName(), home.toString());
            process.environment().put("CMD_PROXY_HOME", home.toString());
            process.redirectErrorStream(true).redirectOutput(log.toFile());
            Process child = process.start();
            try {
                assertTrue("Background indexing probe timed out", child.waitFor(25, TimeUnit.SECONDS));
                assertEquals(new String(Files.readAllBytes(log), StandardCharsets.UTF_8), 0, child.exitValue());
                assertEquals(2, requests.size());
                assertEquals(2, requests.get(0).size());
                assertTrue(requests.get(0).stream().anyMatch(text -> text.contains("Extraction first")));
                assertTrue(requests.get(0).stream().anyMatch(text -> text.contains("Extraction second")));
                assertEquals(1, requests.get(1).size());
                assertTrue(requests.get(1).get(0).contains("Dream combined"));
            } finally {
                child.destroyForcibly();
            }
        } finally {
            upstream.stop(0);
        }
    }

    public static class Probe {
        public static void main(String[] args) throws Exception {
            String workspace = "work";
            MemoryFileStore store = new MemoryFileStore(Paths.get(args[0], "memory").toString());
            Path cache = Paths.get(store.getIndexPath(workspace)).resolveSibling(".memory-vectors.bin");
            store.applyActions(workspace, Arrays.asList(add("Extraction first"), add("Extraction second")),
                    store.loadIndex(workspace), 100);
            await(() -> Files.isRegularFile(cache));
            byte[] initial = Files.readAllBytes(cache);

            // Exercise the actual AutoDream writeback using a synthetic model result.
            MemoryIndex index = store.loadIndex(workspace);
            DreamAction merge = new DreamAction();
            merge.setAction(DreamAction.ActionType.MERGE);
            merge.setSourceIds(index.getMemories().stream().map(MemoryEntry::getId).collect(Collectors.toList()));
            DreamAction.MergeResult result = new DreamAction.MergeResult();
            result.setType("project");
            result.setTitle("Dream combined");
            result.setSummary("Updated by AutoDream");
            result.setDetail("Merged memory detail");
            merge.setResult(result);
            java.lang.reflect.Method apply = MemoryDreamer.class.getDeclaredMethod("applyDreamActions",
                    String.class, List.class, MemoryIndex.class);
            apply.setAccessible(true);
            apply.invoke(new MemoryDreamer(new MemoryConfig(), store, null), workspace, Collections.singletonList(merge), index);
            await(() -> changed(cache, initial));

            MemoryIndex combined = store.loadIndex(workspace);
            try {
                store.transaction(workspace, () -> {
                    combined.getMemories().get(0).setSummary("Uncommitted change");
                    store.saveIndex(workspace, combined);
                    throw new IllegalStateException("rollback");
                });
                throw new AssertionError("Expected transaction rollback");
            } catch (IllegalStateException expected) {
                assertEquals("rollback", expected.getMessage());
            }
            assertTrue(store.deleteMemory(workspace, combined.getMemories().get(0).getId()));
            await(() -> Files.notExists(cache));
        }

        private static MemoryAction add(String title) {
            MemoryAction action = new MemoryAction();
            action.setAction(MemoryAction.ActionType.ADD);
            action.setType("project");
            action.setTitle(title);
            action.setSummary(title);
            action.setDetail("Extracted detail");
            return action;
        }

        private static boolean changed(Path path, byte[] old) {
            try {
                return !Arrays.equals(old, Files.readAllBytes(path));
            } catch (java.io.IOException unavailable) {
                return false;
            }
        }

        private static void await(BooleanSupplier condition) throws InterruptedException {
            long timeout = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
            while (!condition.getAsBoolean() && System.nanoTime() < timeout) Thread.sleep(25);
            assertTrue("The committed vector index was not updated", condition.getAsBoolean());
        }
    }
}
