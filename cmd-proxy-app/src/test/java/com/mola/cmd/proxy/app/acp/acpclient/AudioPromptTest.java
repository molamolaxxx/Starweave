package com.mola.cmd.proxy.app.acp.acpclient;

import com.google.gson.*;
import com.mola.cmd.proxy.app.acp.acpclient.agent.CodexAcpProvider;
import com.mola.cmd.proxy.app.acp.acpclient.context.ConversationHistoryManager;
import com.mola.cmd.proxy.app.acp.acpclient.listener.AcpResponseListener;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.*;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class AudioPromptTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void acceptsOnlyExplicitCapabilities() {
        assertFalse(AbstractAcpClient.supportsAudioPrompt(new JsonObject()));
        for (String value : Arrays.asList("true", "{}", "false", "null", "\"true\"")) {
            JsonObject result = JsonParser.parseString("{\"agentCapabilities\":{\"promptCapabilities\":{\"audio\":"
                    + value + "}}}").getAsJsonObject();
            assertEquals(value.equals("true") || value.equals("{}"), AbstractAcpClient.supportsAudioPrompt(result));
        }
    }

    @Test public void filtersFilesAndPreservesBytes() throws Exception {
        File big = temp.newFile("big.wav");
        try (RandomAccessFile f = new RandomAccessFile(big, "rw")) { f.setLength(AudioPrompt.MAX_BYTES + 1L); }
        File mp3 = temp.newFile("music.MP3");
        byte[] data = {1,2,3,4};
        Files.write(mp3.toPath(), data);
        JsonArray blocks = new JsonArray();
        AudioPrompt.append(blocks, Arrays.asList(big.getPath(), temp.newFile("empty.wav").getPath(),
                "missing.ogg", "other.txt", mp3.getPath()));
        assertEquals(1, blocks.size());
        JsonObject audio = blocks.get(0).getAsJsonObject();
        assertEquals("audio/mpeg", audio.get("mimeType").getAsString());
        assertArrayEquals(data, Base64.getDecoder().decode(audio.get("data").getAsString()));
    }

    @Test public void sendsOnlyNewAudioAfterHandshake() throws Exception {
        AcpClientIdentity id = AcpClientIdentity.main("audio", "audio", "audio");
        AcpClient client = new AcpClient(new CodexAcpProvider(), ".", id, null,
                new ConversationHistoryManager(id, temp.newFolder().toPath()));
        File wav = temp.newFile("clip.WAV");
        Files.write(wav.toPath(), new byte[]{1,2,3});
        client.sessionId = "test";
        try {
            for (boolean enabled : new boolean[]{true,false}) {
                client.writer = new BufferedWriter(new StringWriter());
                client.reader = new BufferedReader(new StringReader("{\"id\":" + client.idCounter.get()
                        + ",\"result\":{\"agentCapabilities\":{\"promptCapabilities\":{\"audio\":" + enabled + "}}}}\n"));
                client.initialize();
                JsonArray blocks = send(client, wav.getPath(), Collections.singleton(wav.getPath()));
                assertEquals(enabled ? 2 : 1, blocks.size());
                assertTrue(blocks.get(0).getAsJsonObject().get("text").getAsString().contains(wav.getPath()));
                if (enabled) {
                    JsonObject audio = blocks.get(1).getAsJsonObject();
                    assertEquals("audio", audio.get("type").getAsString());
                    assertEquals("audio/wav", audio.get("mimeType").getAsString());
                    Method redact = AbstractAcpClient.class.getDeclaredMethod("redactSensitiveJson", JsonObject.class);
                    redact.setAccessible(true);
                    assertFalse(redact.invoke(client, audio).toString().contains("AQID"));
                    assertEquals("AQID", audio.get("data").getAsString());
                }
                assertEquals(1, send(client, wav.getPath(), Collections.emptySet()).size());
            }
        } finally { client.close(); }
    }

    private JsonArray send(AcpClient client, String history, Collection<String> current) throws Exception {
        StringWriter wire = new StringWriter();
        CountDownLatch done = new CountDownLatch(1);
        client.writer = new BufferedWriter(wire) {
            public void flush() throws IOException { super.flush(); done.countDown(); }
        };
        client.reader = new BufferedReader(new StringReader("{\"id\":\"" + client.idCounter.get()
                + "\",\"result\":{\"stopReason\":\"end_turn\"}}\n"));
        Method send = AcpClient.class.getDeclaredMethod("sendPrompt", String.class, Collection.class,
                Collection.class, List.class, AcpResponseListener.class, PromptOptions.class);
        send.setAccessible(true);
        send.invoke(client, "music", Collections.singleton(history), current, Collections.emptyList(),
                new AcpResponseListener() {
                    public void onMessage(String text) {}
                    public void onToolCall(String id, String title, String status, JsonObject update) {}
                    public void onComplete(String text) {}
                    public void onError(Exception error) { throw new AssertionError(error); }
                }, PromptOptions.defaults());
        assertTrue(done.await(5, TimeUnit.SECONDS));
        return JsonParser.parseString(wire.toString()).getAsJsonObject().getAsJsonObject("params").getAsJsonArray("prompt");
    }
}
