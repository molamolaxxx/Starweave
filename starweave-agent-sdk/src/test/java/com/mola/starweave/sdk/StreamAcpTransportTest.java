package com.mola.starweave.sdk;

import com.google.gson.JsonObject;
import org.junit.Test;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.Assert.*;

public class StreamAcpTransportTest {
    private StreamAcpTransport incomingTransport() {
        return new StreamAcpTransport("runtime", new AgentConnection() {
            public void send(JsonObject frame) { }
            public JsonObject read() throws IOException { throw new EOFException(); }
            public boolean isAlive() { return true; }
            public void close() { }
        });
    }

    private JsonObject fullQueueMessage() {
        JsonObject message = new JsonObject();
        message.addProperty("text", "");
        int overhead = (message.toString() + "\n").getBytes(StandardCharsets.UTF_8).length;
        char[] text = new char[32 * 1024 * 1024 - overhead];
        Arrays.fill(text, 'x');
        message.addProperty("text", new String(text));
        return message;
    }

    @Test public void buffersAndReads32MiBWithoutConcurrentConsumer() throws Exception {
        StreamAcpTransport transport = incomingTransport();
        try {
            transport.accept(fullQueueMessage());
            assertTrue(transport.isAlive());
            byte[] buffer = new byte[8192];
            int remaining = 32 * 1024 * 1024;
            int last = -1;
            while (remaining > 0) {
                int count = transport.input().read(buffer, 0, Math.min(buffer.length, remaining));
                assertTrue(count > 0);
                last = buffer[count - 1]; remaining -= count;
            }
            assertEquals('\n', last);
            JsonObject next = new JsonObject(); next.addProperty("id", 2);
            transport.accept(next);
            assertEquals('{', transport.input().read());
        } finally { transport.close(); }
    }

    @Test public void overflowStillClosesOnlyTheRuntime() throws Exception {
        StreamAcpTransport transport = incomingTransport();
        try {
            transport.accept(fullQueueMessage());
            try { transport.accept(new JsonObject()); fail("full queue must reject another message"); }
            catch (IOException expected) { assertTrue(expected.getMessage().contains("reader queue full")); }
            assertFalse(transport.isAlive());
            try { transport.input().read(); fail("reader must receive the failure"); }
            catch (IOException expected) { assertTrue(expected.getMessage().contains("reader queue full")); }
        } finally { transport.close(); }
    }

    @Test public void retainsTransformErrorAndDoesNotContaminateFollowingFrame() throws Exception {
        List<JsonObject> sent = new ArrayList<>();
        AgentConnection connection = new AgentConnection() {
            public void send(JsonObject frame) { sent.add(frame); }
            public JsonObject read() throws IOException { throw new EOFException(); }
            public boolean isAlive() { return true; }
            public void close() { }
        };
        StreamAcpTransport transport = new StreamAcpTransport("runtime", connection, message -> {
            if ("unsupported".equals(Wire.str(message, "method"))) throw new IllegalArgumentException("MCP transport is not supported");
            return message;
        });
        try {
            try {
                transport.output().write("{\"id\":1,\"method\":\"unsupported\"}\n".getBytes(StandardCharsets.UTF_8));
                fail("unsupported transport must fail");
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains("MCP transport is not supported"));
                assertTrue(expected.getCause() instanceof IllegalArgumentException);
            }
            assertTrue(sent.isEmpty());
            transport.output().write("{\"id\":2,\"method\":\"initialize\"}\n".getBytes(StandardCharsets.UTF_8));
            assertEquals(1, sent.size());
            assertEquals(2, sent.get(0).getAsJsonObject("message").get("id").getAsInt());
        } finally { transport.close(); }
    }
}
