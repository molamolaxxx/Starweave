package com.mola.cmd.proxy.app.acp.acpclient;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Base64;
import java.util.Collection;
import java.util.Locale;

final class AudioPrompt {
    private static final Logger LOG = LoggerFactory.getLogger(AudioPrompt.class);
    // Bound total raw bytes per request before Base64 and JSON expansion.
    static final int MAX_BYTES = 32 * 1024 * 1024;

    private AudioPrompt() {}

    static void append(JsonArray prompt, Collection<String> paths) {
        if (paths == null) return;
        int remaining = MAX_BYTES;
        for (String path : paths) {
            String mime = mimeType(path);
            if (mime == null) continue;
            try {
                Path file = Paths.get(path);
                long size = Files.size(file);
                if (!Files.isRegularFile(file) || size <= 0 || size > remaining) {
                    LOG.warn("音频为空、非普通文件或超过本轮内嵌上限，仅保留路径: {}", path);
                    continue;
                }
                byte[] bytes = new byte[(int) size];
                try (InputStream in = Files.newInputStream(file)) {
                    new java.io.DataInputStream(in).readFully(bytes);
                    if (in.read() != -1) throw new IOException("Audio file changed during read");
                }
                JsonObject block = new JsonObject();
                block.addProperty("type", "audio");
                block.addProperty("mimeType", mime);
                block.addProperty("data", Base64.getEncoder().encodeToString(bytes));
                prompt.add(block);
                remaining -= bytes.length;
            } catch (IOException | SecurityException e) {
                LOG.warn("读取音频失败，仅保留路径: {}", path, e);
            }
        }
    }

    static String mimeType(String path) {
        if (path == null || path.lastIndexOf('.') < 0) return null;
        switch (path.substring(path.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT)) {
            case "wav": return "audio/wav";
            case "mp3": return "audio/mpeg";
            case "m4a": return "audio/mp4";
            case "flac": return "audio/flac";
            case "ogg": case "opus": return "audio/ogg";
            case "webm": return "audio/webm";
            default: return null;
        }
    }
}
